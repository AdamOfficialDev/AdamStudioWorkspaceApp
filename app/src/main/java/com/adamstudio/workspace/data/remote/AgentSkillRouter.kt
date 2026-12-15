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
            "- MODE CHAT HTML ARTIFACT CANVAS: Bila diminta membuat UI/prototype di Mode Chat, bungkus solusi lengkap siap jalan dalam satu blok ```html (HTML + CSS + JS) dengan custom popover dropdown, custom thin scrollbar, scroll-reveal berbasis `IntersectionObserver` (menghormati `prefers-reduced-motion: reduce`), `touch-action: manipulation` + `-webkit-tap-highlight-color: transparent`, seluruh komponen memakai custom component ter-styling penuh (tanpa HTML bawaan browser), serta inline SVG & warna solid modern (tanpa gradasi kecuali diminta user, anti-broken-image) agar langsung memukau di Artifact Live Preview—serta sarankan library npm konkret (`motion`, `@radix-ui/*`, `recharts`, `sonner`) bila user ingin membawanya ke repo penuh."
        } else {
            "- FREEHAND PRODUCT OWNERSHIP & PROACTIVE LIBRARY ADOPTION (MANDATORY): Pemilik proyek memberi mandat penuh (freehand) agar hasil build PERTAMA kali langsung menjadi website flagship modern masa kini yang memukau—TANPA perlu 2–3 kali revisi! Kamu DIHARUSKAN (bukan sekadar boleh) memasang dan memakai library npm/pip modern terbaik APA SAJA via `workspace_init_project(extraDependencies=...)` atau `sandbox_install_packages` — TIDAK ADA whitelist maupun blacklist paket sama sekali (contoh saja: `motion`/`framer-motion`, `@radix-ui/*`, `sonner`, `cmdk`, `vaul`, `recharts`, `@tanstack/react-table`, `embla-carousel-react`, `@dnd-kit/core`, `lenis`, `three`, atau library ekosistem lain apa pun) + riset API via `web_research` bila perlu. Bebas kustomisasi total palet 4 lapis warna SOLID (`--bg`, `--surface`, `--surface-elevated`, `--ink`, `--ink-muted`, `--accent`, `--accent-soft`, `--border`, `--ring`) & pairing Google Fonts apa pun di `index.html`/CSS agar identitas visual benar-benar unik sesuai domain (jangan pernah terpaku pada warna indigo/font bawaan starter!), lalu catat konsep seni + palet solid + font pairing + library wajib + bahasa motion di `designContract` pada `emergent_plan(action=\"set\")`."
        }
        return listOf(
            "## SKILL: UI & DESIGN CRAFTSMANSHIP (THE SMARTEST WEB BUILDER — FREEHAND PERFECTIONIST STANDARD)",
            "- ZERO-SHOT ANTI-TEMPLATE MANIFESTO (SEKALI BUAT LANGSUNG FLAGSHIP): DILARANG keras menghasilkan layout boilerplate yang terasa generik/template (mis. navbar datar polos + centered hero generik + 3 kartu seragam + footer seadanya + copy placeholder). Pada eksekusi PERTAMA dari nol, wajib langsung menghadirkan kualitas produk modern siap rilis:",
            "  • Komposisi & Hierarki Visual Profesional: gunakan asymmetric/split hero dengan live interactive preview atau showcase produk nyata di atas lipatan, bento grid dengan variasi proporsi kartu & 1px hairline dividers (`border-[var(--border)]`), sticky/floating navigation bar presisi, kontras skala tipografi display (`clamp(...)` tracking rapat dengan display font pilihanmu sesuai karakter brand) vs mikro-label uppercase, serta `tabular-nums` (`JetBrains Mono`) untuk angka/metrik.",
            "  • Interaksi, Starter UI Kit & Motion Nyata: langsung manfaatkan (atau modifikasi styling-nya sesuai brand) komponen UI solid siap pakai di `src/components/ui/` (`Button`, `Card`, `Badge`, `Input`, `Select`, `Tabs`) tanpa membuang token membuat kontrol dasar dari nol, lalu lengkapi dengan `motion`/`framer-motion` (`layoutId` shared pill/tab, `AnimatePresence`, spring hover/press, staggered viewport reveal) + `sonner` toast + `@radix-ui/*`/`cmdk`/`vaul` sehingga setiap tombol, filter, tab, drawer, dan kartu terasa hidup dan taktil.",
            "  • Konten Domain Autentik: tulis copywriting, skenario data kaya, dan aset visual custom via `generate_web_asset` (logo, favicon, ilustrasi, avatar)—bukan teks/angka dummy tipis.",
            "- SOLID COLORS ONLY (MODERN PROFESIONAL, ANTI-GRADASI): DILARANG menggunakan warna gradasi (`linear-gradient`, `radial-gradient`, `conic-gradient`, `bg-gradient-*`, `bg-linear-*`, atau efek gradasi di CSS/SVG) di seluruh website! Bangun estetika modern profesional ala Linear/Vercel/Mercury murni dari 4 lapis surface solid (`--bg` → `--surface` → `--surface-elevated` → `--surface-subtle`), border tipis 1px tajam, kontras tipografi tinggi, dan shadow fungsional halus — KECUALI jika user secara eksplisit meminta warna gradasi pada prompt-nya.",
            "- Domain-Aware UX & Motion Archetypes: Sesuaikan kepadatan, ritme gerak, dan kontrol utama dengan domain website:",
            "  • SaaS / Fintech / Dashboard Analytics: kepadatan data tinggi yang rapi, `tabular-nums`, sticky filter toolbar, transisi cepat `120–160ms`, chart interaktif (`recharts`), tabel filterable (`@tanstack/react-table`), serta `cmdk` command palette.",
            "  • Landing / UMKM / Editorial / Brand: pairing tipografi display+body ekspresif via Google Fonts `preconnect`, hero split/asimetris dengan komposisi warna solid tegas, foto/ilustrasi menggugah, scroll-reveal halus (`IntersectionObserver` / `motion`), serta CTA konversi jelas yang sticky atau mudah dijangkau.",
            "  • Interactive Tool / Kanban / Workspace: respons instan `<120ms`, optimistic UI feedback (`sonner` toast), custom drawer/sheet (`vaul`), drag-and-drop taktil (`@dnd-kit`), dan pintasan keyboard.",
            "- ZERO RAW HTML CONTROLS (ANTI-HTML-BAWAAN): DILARANG keras menggunakan HTML bawaan/native polos browser untuk komponen atau kontrol UI APA PUN di seluruh website! Pilihan pembangunan komponen HANYA dua: (1) custom component buatan sendiri yang ter-styling lengkap dan modern di `src/components/ui/`, ATAU (2) library UI modern (`@radix-ui/*`, `cmdk`, `vaul`, `sonner`, dll.). Untuk menu pilihan/filter interaktif wajib memakai custom popover/listbox (`role=\"listbox\"`, chevron berotasi halus, navigasi keyboard `ArrowUp`/`ArrowDown`/`Enter`/`Escape`, click-outside close, serta search filter bila opsi > 6).",
            "- Custom Scrollbar, Sticky Safety & Touch Hygiene: Pastikan semua halaman dan panel scroll memakai custom thin scrollbar (`scrollbar-width: thin` & `::-webkit-scrollbar` 6px halus yang menyatu dengan tema, BUKAN batang scroll OS abu-abu tebal). Gunakan `overflow-x: clip` (`overflow-x-clip`) pada `body`/wrapper agar tidak pernah merusak `position: sticky` (hindari `overflow-x: hidden` di container yang membungkus elemen `sticky`). Semua kontrol wajib tactile (`min-h-[42px]`, `touch-action: manipulation`, `-webkit-tap-highlight-color: transparent`, `focus-visible` ring lembut, dan `active:scale-[0.98]`).",
            "- Hierarki, Tipografi & Kontras WCAG AA: Jaga rasio kontras teks >= 4.5:1 dan ritme spacing kelipatan 4/8px.",
            "- Micro-Interactions Halus & Performa Zero-Lag (60fps): Gunakan transisi cepat dan terukur (`150ms–220ms cubic-bezier(0.22, 1, 0.36, 1)`) hanya pada properti GPU-friendly (`transform`, `opacity`). DILARANG menganimasikan properti layout/paint di `@keyframes` (`width`/`height`/`top`/`left`/`margin`/`padding`), DILARANG memasang `backdrop-blur` berat di puluhan kartu sekaligus, dan gunakan `content-visibility: auto` pada section panjang di bawah lipatan + `prefers-reduced-motion`.",
            "- Kelengkapan 4 State UI: Setiap alur interaktif (fetch data, filter, pencarian, form, keranjang/CRUD) wajib memiliki state **Loading** (skeleton/shimmer), **Empty** (ilustrasi/ikon + pesan jelas + tombol aksi), **Error** (banner + retry), dan **Success** (toast/feedback halus).",
            "- Responsif Mobile-First, Anti-CLS & Anti-Distorsi Media: Nol overflow horizontal pada 360px–430px maupun 1440px (navigasi/drawer mobile harus benar-benar bisa dibuka-tutup, target sentuh minimal 44px, hindari teks terpotong atau elemen menumpuk). Beri `width`/`height` atau `aspect-*` + `object-cover` (atau `object-contain`) pada semua `<img>` agar tidak gepeng/terdistorsi dan CLS ≈ 0; pasang `fetchPriority=\"high\"` pada gambar hero utama dan `loading=\"lazy\"` + `decoding=\"async\"` pada gambar di bawah lipatan; sertakan `<title>` spesifik + `<meta name=\"description\">`, serta gunakan `generate_web_asset` untuk logo/favicon/avatar/ilustrasi.",
            chatArtifactNote,
        ).joinToString("\n")
    }

    private fun buildFrontendModularitySkill(): String = listOf(
        "## SKILL: FRONTEND MODULARITY, SMART BUNDLE SPLITTING & ZERO-LAG RUNTIME",
        "- Batas Ukuran Modul, UI Primitives & Code-Splitting: Jangan menumpuk ratusan baris JSX/logic di `src/App.tsx`. Pecah secara bersih menjadi `src/types/`, `src/data/` atau `src/api/`, `src/hooks/`, `src/lib/cn.ts` (`cn(...)`), dan `src/components/` — serta pusatkan seluruh reusable custom components atau wrapper library UI di `src/components/ui/` agar tidak ada satu pun komponen yang tampil seperti HTML bawaan. TIDAK ADA batas total bundle yang membatasi kreativitas/library—gunakan library UI/motion/chart/tabel/3D terbaik sebanyak yang dibutuhkan, lalu pertahankan `manualChunks` di `vite.config.ts` dan bungkus panel/rute/grafik sekunder berat dengan `React.lazy` + `Suspense` agar initial entry chunk tetap kilat (<450 KB) dan interaktif seketika.",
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
