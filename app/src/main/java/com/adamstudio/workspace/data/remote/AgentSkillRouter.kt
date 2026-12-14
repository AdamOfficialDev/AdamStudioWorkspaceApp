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
        """\b(ui|ux|design|desain|tampilan|layout|halaman|page|landing|dashboard|komponen|component|section|card|modal|drawer|tabs?|form|tabel|table|chart|grafik|css|tailwind|html|react|frontend|web|website|rapikan|percantik|responsive|mobile|tema|warna|dark\s*mode|hero|header|footer|navbar|sidebar|tombol|button|ikon|icon|font|tipografi|typography|animasi|animation|grid|pricing|checkout|login|register|portal|toko|umkm|katalog|catalog|kasir|booking|reservasi|invoice|portofolio|portfolio|e-?commerce|marketplace|kanban|dropdown|select|scrollbar|popover|dialog|toast)\b""",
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

    internal fun isFrontendScopePath(path: String): Boolean =
        frontendPathRegex.containsMatchIn(path.trim())

    internal fun buildSubAgentUiGuidance(): String =
        listOf(
            buildUiDesignSkill(BuilderMode.EMERGENT),
            buildFrontendModularitySkill(),
        ).joinToString("\n\n")

    private fun buildUiDesignSkill(builderMode: BuilderMode): String {
        val chatArtifactNote = if (builderMode == BuilderMode.CHAT) {
            "- Bila diminta membuat UI/prototype di Mode Chat, bungkus solusi lengkap siap jalan dalam satu blok ```html (HTML + CSS + JS) dengan custom dropdown/popover, custom thin scrollbar, dan micro-interaction halus agar langsung memukau di Artifact Live Preview—serta sarankan library npm konkret bila user ingin membawanya ke repo React/Next.js penuh."
        } else {
            "- FREEHAND PRODUCT OWNERSHIP & PROACTIVE LIBRARY ADOPTION: Pemilik proyek memberi hak akses penuh (freehand) untuk mengaudit dan merombak UI/UX, micro-interaction, struktur komponen, serta performa hingga standar perfeksionis! Tetapkan token semantik (`--bg`, `--surface`, `--surface-elevated`, `--ink`, `--ink-muted`, `--accent`, `--accent-soft`, `--border`, `--ring`) di CSS root & catat palet + font pairing + library UI + bahasa motion di `designContract` pada `emergent_plan(action=\"set\")`. Bebas pilih tema Terang/Editorial/Hangat atau Gelap sesuai domain. Kapan pun komponen butuh interaksi kelas flagship (transisi spring, command palette, drawer, toast, chart, data table, carousel, drag-and-drop), PROAKTIF pasang library modern via `sandbox_install_packages` (mis. `motion`/`framer-motion`, `@radix-ui/*`, `sonner`, `cmdk`, `vaul`, `recharts`, `@tanstack/react-table`, `embla-carousel-react`, `@dnd-kit/core`) + riset API via `web_research` bila perlu—JANGAN memaksakan komponen manual yang terasa kaku."
        }
        return listOf(
            "## SKILL: UI & DESIGN CRAFTSMANSHIP (THE SMARTEST WEB BUILDER — FREEHAND PERFECTIONIST STANDARD)",
            "- Anti-AI-Slop & Komposisi Flagship: Hindari gradien ungu-biru klise, hindari grid kartu identik yang terasa seperti template HTML polos, dan DILARANG memakai teks dummy ('Lorem ipsum', 'Card 1'), gambar pecah, atau link `href=\"#\"` mati. Gunakan ritme layout modern (asymmetric/split hero, bento grid bervariasi, surface hierarchy berlapis, subtle hairline border, dan `tabular-nums` untuk angka/harga/metrik).",
            "- ZERO RAW HTML CONTROLS (ANTI-HTML-MENTAH): DILARANG memakai `<select>` native polos, `<input type=\"date\">` polos, checkbox/radio OS default, atau `window.alert`/`confirm` bawaan browser! Setiap dropdown/filter WAJIB dibangun sebagai custom popover/listbox component (`role=\"listbox\"`, chevron berotasi halus, keyboard `ArrowUp`/`ArrowDown`/`Enter`/`Escape`, click-outside close, serta search filter bila opsi > 6). Gunakan custom segmented tabs, custom toggle switch, serta custom modal/toast non-blocking.",
            "- Custom Scrollbar & Form Tactile: Pastikan semua halaman dan panel scroll memakai custom thin scrollbar (`scrollbar-width: thin` & `::-webkit-scrollbar` 6px halus yang menyatu dengan tema, BUKAN batang scroll OS abu-abu tebal). Semua input & tombol wajib terasa tactile (`min-h-[42px]`, padding lega, border semantik, `focus-visible` ring lembut, hover state jelas, dan tekan `active:scale-[0.98]`).",
            "- Hierarki, Tipografi & Kontras WCAG AA: Pilih karakter visual sesuai domain nyata (UMKM/kuliner: hangat, foto/ilustrasi produk menggugah & CTA konversi jelas; SaaS/Fintech: bersih, padat metrik, kontras tajam; Editorial/Portofolio: tipografi display+body ekspresif via Google Fonts `preconnect` + ruang napas lega). Jaga rasio kontras teks >= 4.5:1 dan ritme spacing kelipatan 4/8px.",
            "- Micro-Interactions Halus & Performa Zero-Lag (60fps): Gunakan transisi cepat dan terukur (`150ms–220ms cubic-bezier(0.22, 1, 0.36, 1)`) hanya pada properti GPU-friendly (`transform`, `opacity`) untuk hover lift kartu, buka-tutup dropdown/modal/drawer, serta skeleton shimmer saat loading. DILARANG menganimasikan `width`/`height`/`top`/`left`, DILARANG memasang `backdrop-blur` berat di puluhan kartu sekaligus, dan gunakan `content-visibility: auto` pada section panjang di bawah lipatan + `prefers-reduced-motion`.",
            "- Kelengkapan 4 State UI: Setiap alur interaktif (fetch data, filter, pencarian, form, keranjang/CRUD) wajib memiliki state **Loading** (skeleton/shimmer), **Empty** (ilustrasi/ikon + pesan jelas + tombol aksi), **Error** (banner + retry), dan **Success** (toast/feedback halus).",
            "- Responsif Mobile-First & Anti-CLS Media: Nol overflow horizontal pada 360px–430px maupun 1440px (navigasi/drawer mobile harus benar-benar bisa dibuka-tutup, target sentuh minimal 44px, hindari teks terpotong). Beri `width`/`height` atau `aspect-*` pada semua `<img>`/media agar CLS ≈ 0, pasang `loading=\"lazy\"` + `decoding=\"async\"`, sertakan `<title>` spesifik + `<meta name=\"description\">`, dan gunakan `generate_web_asset` untuk logo/favicon/avatar/ilustrasi tanpa broken link.",
            chatArtifactNote,
        ).joinToString("\n")
    }

    private fun buildFrontendModularitySkill(): String = listOf(
        "## SKILL: FRONTEND MODULARITY, SMART BUNDLE SPLITTING & ZERO-LAG RUNTIME",
        "- Batas Ukuran Modul, UI Primitives & Code-Splitting: Jangan menumpuk ratusan baris JSX/logic di `src/App.tsx`. Pecah secara bersih menjadi `src/types/`, `src/data/` atau `src/api/`, `src/hooks/`, dan `src/components/` (termasuk reusable UI primitives seperti custom `Select`, `Button`, `Modal`, `Toast` di `src/components/ui/`). Saat memasang library kaya fitur (`recharts`, `motion`, `@tanstack/react-table`, editor, dsb.), gunakan impor spesifik yang tree-shakeable dan bungkus panel/rute berat dengan `React.lazy` + `Suspense` agar chunk JS awal tetap ramping (<350 KB) dan interaktif seketika.",
        "- Aksesibilitas & Semantik: Gunakan landmark semantik (`header`, `nav`, `main`, `section`, `footer`), `<label>` terhubung pada input, `alt` deskriptif pada `<img>`, `aria-label` / `aria-expanded` / `aria-selected` untuk tombol ikon & custom dropdown/tabs, serta `focus-visible` ring yang jelas.",
        "- Performa State & Render: Hindari efek samping di body render, isi dependency array `useEffect` secara akurat, debounce input pencarian/filter (`150–250ms`), gunakan `useMemo`/`useCallback` atau paginasi untuk daftar panjang, dan pisahkan seed data ke modul terpisah.",
    ).joinToString("\n")

    private fun buildBackendSecuritySkill(): String = listOf(
        "## SKILL: BACKEND, API & SECURITY",
        "- Validasi Batas Input: Validasi seluruh `req.body`, `req.params`, dan `req.query` sebelum diproses; kembalikan status HTTP konsisten (`400`, `401`, `403`, `404`, `409`, `500`) dengan JSON error terstruktur.",
        "- Keamanan & Rahasia: DILARANG hardcode API key, JWT secret, atau credential di kode frontend/backend. Gunakan `process.env.*` dengan fallback aman/pesan konfigurasi jelas, serta sanitasi path/query agar bebas SQL injection atau path traversal.",
        "- Kontrak API Konsisten: Catat daftar endpoint + bentuk payload request/response pada `apiContract` di `emergent_plan(action=\"set\")` supaya frontend dan backend selalu sinkron.",
    ).joinToString("\n")

    private fun buildSurgicalDebugSkill(): String = listOf(
        "## SKILL: SURGICAL DEBUG & SMART REPO UPGRADE",
        "- Graph Trace First: Panggil `code_trace_feature(featureQuery)` 1x untuk langsung memetakan rantai import/dependen/API/simbol relevan secara lengkap, dan gunakan `workspace_read_files(path, symbolName=...)` bila ingin mengambil fungsi besar di file ribuan baris sekaligus.",
        "- Scope Bedah vs Upgrade Freehand: Untuk bug crash/logika/API murni, lakukan patch bedah atomik lintas file via `workspace_patch_files` tanpa merusak fitur yang sudah jalan. Namun bila konteksnya adalah audit/peningkatan/perombakan UI/UX atau performa pada repo yang ada, gunakan `workspace_snapshot(action=\"checkpoint\")` lalu bebas merombak komponen, micro-interaction, serta memasang library modern via `sandbox_install_packages` agar kualitas UI/UX naik kelas drastis.",
        "- Cek Dampak Pemanggil & QA Terarah: Periksa `callerUsages`, `impactedFiles`, serta `qaTargets` lalu perbarui semua pemanggilnya sekaligus.",
    ).joinToString("\n")
}
