package com.adamstudio.workspace.harness.prompt

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace

import com.adamstudio.workspace.domain.HarnessSpecAuditGuard

internal enum class AgentSkillDomain(val label: String) {
    UI_DESIGN("UI & Design Craftsmanship"),
    FRONTEND_MODULAR("Frontend Modularity & A11y"),
    BACKEND_SECURITY("Backend, API & Security"),
    SURGICAL_DEBUG("Surgical Debug & Refactor"),
    HARNESS_ARCHITECTURE("Agent Loop & State Architecture"),
    TOOL_SCHEMA_CONTRACTS("Tool Schema & Parallel Safety"),
    HARNESS_GUARDS_SECURITY("Guardrails, Security & Error Honesty"),
    PORTABLE_SPEC("Portable Spec Authoring"),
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
        deduplicatePrimaryWorkflow: Boolean = false,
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
        val isPureQuestion = isPureQuestionOnlyPrompt(prompt, hasVisualTarget)

        val domains = linkedSetOf<AgentSkillDomain>()

        if (builderMode == BuilderMode.EMERGENT) {
            val isPureBackendOnlyTask = asksBackend && !asksUi && !hasVisualTarget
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
        } else if (builderMode == BuilderMode.REANIMATE) {
            if (!isPureQuestion) {
                domains += AgentSkillDomain.UI_DESIGN
                domains += AgentSkillDomain.FRONTEND_MODULAR
            }
            if (asksDebug && (allPaths.isNotEmpty() || workspace?.lastBuildError != null || domains.isEmpty())) {
                domains += AgentSkillDomain.SURGICAL_DEBUG
            }
        } else if (builderMode == BuilderMode.HARNESS_BUILDER) {
            val hasHarnessWebUi = HarnessSpecAuditGuard.hasDetectedWebUi(
                files = workspace?.files.orEmpty(),
                vmFileTree = workspace?.vmFileTree.orEmpty(),
                userPrompt = prompt,
            ) || hasVisualTarget
            domains += AgentSkillDomain.HARNESS_ARCHITECTURE
            domains += AgentSkillDomain.TOOL_SCHEMA_CONTRACTS
            domains += AgentSkillDomain.HARNESS_GUARDS_SECURITY
            domains += AgentSkillDomain.PORTABLE_SPEC
            if (hasHarnessWebUi && !isPureQuestion) {
                domains += AgentSkillDomain.UI_DESIGN
                domains += AgentSkillDomain.FRONTEND_MODULAR
            }
            if (asksDebug && (allPaths.isNotEmpty() || workspace?.lastBuildError != null)) {
                domains += AgentSkillDomain.SURGICAL_DEBUG
            }
        } else {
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
        val dedupUiWithPrimary = deduplicatePrimaryWorkflow &&
            (builderMode == BuilderMode.REANIMATE || builderMode == BuilderMode.EMERGENT)
        val sections = buildList {
            add(header)
            if (AgentSkillDomain.HARNESS_ARCHITECTURE in domains) add(buildHarnessArchitectureSkill())
            if (AgentSkillDomain.TOOL_SCHEMA_CONTRACTS in domains) add(buildToolSchemaContractsSkill())
            if (AgentSkillDomain.HARNESS_GUARDS_SECURITY in domains) add(buildHarnessGuardsSecuritySkill())
            if (AgentSkillDomain.PORTABLE_SPEC in domains) add(buildPortableSpecSkill())
            if (AgentSkillDomain.UI_DESIGN in domains) add(buildUiDesignSkill(builderMode, deduplicatePrimary = dedupUiWithPrimary))
            if (AgentSkillDomain.FRONTEND_MODULAR in domains) add(buildFrontendModularitySkill(builderMode, deduplicatePrimary = dedupUiWithPrimary))
            if (AgentSkillDomain.BACKEND_SECURITY in domains) add(buildBackendSecuritySkill())
            if (AgentSkillDomain.SURGICAL_DEBUG in domains) add(buildSurgicalDebugSkill())
        }

        return SkillRoutingResult(
            activeDomains = domains,
            systemSection = sections.joinToString("\n\n"),
        )
    }

    internal fun isPureQuestionOnlyPrompt(prompt: String, hasVisualTarget: Boolean = false): Boolean =
        !hasVisualTarget &&
            pureQuestionOnlyRegex.containsMatchIn(prompt.trim()) &&
            !Regex("""\b(buat|buatkan|bikinkan|bikin|ubah|edit|perbaiki|fix|bangun|tambah|rapikan|rapihin|modif|modifikasi|migrasi|refactor|clone|klon)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(prompt.trim())

    internal fun isFrontendScopePath(path: String): Boolean =
        frontendPathRegex.containsMatchIn(path.trim())

    internal fun buildSubAgentUiGuidance(builderMode: BuilderMode = BuilderMode.EMERGENT): String =
        listOf(
            buildUiDesignSkill(builderMode),
            buildFrontendModularitySkill(builderMode),
        ).joinToString("\n\n")

    private fun buildUiDesignSkill(
        builderMode: BuilderMode,
        deduplicatePrimary: Boolean = false,
    ): String {
        if (builderMode == BuilderMode.REANIMATE) {
            if (deduplicatePrimary) {
                return listOf(
                    "## SKILL: REMOTION LAYOUT HYGIENE (DELTA — melengkapi workflow Reanimate di atas)",
                    "- **Mode `'standard'` vs `'social'`**: `'standard'` wajib simetris penuh (`paddingLeft === paddingRight`) di semua rasio; `'social'` memberi safe-zone kanan/bawah khusus portrait (`9:16`/`4:5`) dengan header, konten, caption, dan footer HUD pada satu sumbu kiri-kanan.",
                    "- **Vertical centering adaptif**: 1 section wajib dead-center di dalam `safeTop..safeBottom`; 2–3+ section bungkus dalam flex-column terpusat dengan `gap` berbasis `baseUnit` (dilarang hardcode koordinat pixel kecil seperti `left: 28`, `bottom: 34`, `height: 26`).",
                    "- **Footer HUD tunggal (anti-duplikasi)**: pertahankan satu bar Unified Audio HUD di `MainVideo.tsx`; dilarang menambahkan teks `TIME` atau waveform kedua di `src/remotion/scenes/*.tsx`.",
                    "- **Fisika gerak**: gunakan `spring({ damping: 14, stiffness: 160, mass: 0.9 })` + `interpolate(..., { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' })`, ukuran responsif terhadap `useVideoConfig()`.",
                ).joinToString("\n")
            }
            return listOf(
                "## SKILL: MOTION DESIGN CRAFTSMANSHIP & LOCKED REMOTION STUDIO SHELL",
                "- STUDIO TEMPLATE TERKUNCI (DILARANG MENULIS ULANG `src/App.tsx`): Template web player di `src/App.tsx`, `src/main.tsx`, `src/index.css`, dan `index.html` sudah dibangun permanen (modern mobile-first, 60fps zero-lag, Light/Dark mode instan, kontrol rasio, Safe Zone, palet 2-warna, mixer audio/caption, timeline scene, & download MP4). **DILARANG keras menulis ulang, merombak, atau mendesain ulang `src/App.tsx` atau `src/index.css` untuk video baru** (kecuali user secara eksplisit meminta modifikasi UI halaman web player-nya). Fokuskan 100% kode dan waktu eksekusi pada video Remotion di `src/remotion/*`, audio, dan `sandbox_render_remotion`!",
                "- ESTETIKA VIDEO REMOTION SOLID-FIRST (DEFAULT TANPA GRADASI): Gunakan fondasi warna **solid kontras tinggi** (background & kartu crisp tegas, `border` solid tajam, tipografi kinetik `tabular-nums`). **DILARANG memakai gradasi (`linear-gradient`/`radial-gradient`/`<linearGradient>`) secara default** kecuali user secara eksplisit memintanya — dan bila diminta pun maksimal **2 warna sekeluarga yang harmonis** (`accentHex` → `secondaryHex`). **DILARANG keras** gradasi 3+ warna, pelangi, atau kombinasi warna tabrakan yang merusak keterbacaan.",
                "- FRAMING DINAMIS, MULTI-SPEAKER GRID & PILIHAN EFEK ADAPTIF: Jangan mengunci seluruh video `9:16` di kotak `16:9` kecil dengan bar hitam mati! Gunakan *close-up* besar (`objectFit: 'cover'` + `reframe.keyframes`) untuk 1 pembicara, dan pada *wide-shot* 2–3+ orang gunakan `wideShotLayout`: `'grid-2'`/`'grid-3'` (split camera grid per `faces[]` tanpa audio dobel!) atau `'contain'` di atas panggung solid berpola (`DottedCanvasBackdrop`, bukan hitam polos). Pilih **secara adaptif per genre** (bukan memaksa semua komponen di tiap klip): kombinasikan 24 built-in 3D LUT `.cube` (`src/remotion/lutCatalog.ts` via `cut_clip(lutPreset=..., lutIntensity=...)`), 20 efek FFmpeg baked (`rgb-split`/`film-grain`/`vhs-retro`/`duotone-cobalt`/`duotone-crimson`/`dreamy-soft`/`crisp-sharpen`/`warm-halation`/`comic-edge`/`scanline-crt`/`high-clarity-pop`), 16 `lookPreset`, `directorOverride`, `introHook`, 20 `videoEffects` (`black-and-white`/`bw-dramatic`/`bw-to-color-reveal`/`freeze-reaction`/`sepia-flashback`/`red-alert`/`glitch-snap`/`vhs-scanlines`/`film-dust-flicker`/`rgb-glitch-flash`/`spotlight-focus`/`duotone-tint`/`cool-noir`/`warm-amber-glow`/`vignette-dramatic`/`strobe-flash`/`heartbeat-zoom`/`letterbox-cinematic`), 22 transisi segmen (`wipe-right`/`whip-pan-left`/`whip-pan-right`/`wipe-up`/`wipe-down`/`iris-circle`/`split-curtain`/`diagonal-wipe`/`shutter-bars`/`spin-zoom`/`flash-white`/`fade-black`/`fade-white`/`glitch-slice`/`zoom-through`), `kineticTitles`, `cutaways`/`CUSTOM_CUTAWAYS`, `beatEffects`, `roughjs`/`evolvePath`, 16 Audio FX (`deep-voice`/`chipmunk`/`megaphone`/`hall-reverb`/`underwater-muffled`/`studio-broadcast`/`telephone-old`/`stadium-pa`/`vinyl-lofi`/`bass-boost`/`de-mud-voice`/`robot-flanger`/`whisper-soft`), `extract_frame`, `export_gif`, `stabilize_clip`, serta `outroCta` solid (default handle `@adamofficialai`) agar pas dengan nada pembicara.",
                "- FISIKA GERAK 60FPS & ANTI-BLUR CPU: Gunakan `spring({ damping: 14, stiffness: 160, mass: 0.9 })` + `interpolate(..., { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' })`, animasi **hanya `transform` & `opacity`**, **DILARANG** memakai `backdropFilter: 'blur(...)'`, CSS `filter: blur(...)`, `<feGaussianBlur>`, atau `mixBlendMode` di `src/remotion/*` agar render **Full HD `1080p` (`scale=1.0`, `yuv420p`)** tetap cepat di CPU VM, dan pastikan seluruh ukuran responsif terhadap `width`/`height` dari `useVideoConfig()`.",
                "- LAYOUT RESPONSIF, VERTICAL CENTERING & UNIFIED AUDIO HUD: Selalu gunakan `getVideoLayoutMetrics`, `getSceneStageStyle`, dan `getSectionStackStyle` dari `src/remotion/layout.ts` — **DILARANG** hardcode koordinat pixel kecil (mis. `left: 28`, `bottom: 34`, `height: 26`) atau `paddingRight` asimetris manual di luar `layoutMode === 'social'`.",
                "  • **Mode `'standard'` vs `'social'`**: `'standard'` wajib simetris penuh (`paddingLeft === paddingRight`) di semua rasio (`9:16`, `4:5`, `1:1`, `16:9`). `'social'` memberi ruang aman kanan/bawah khusus portrait (`9:16`/`4:5`) untuk UI TikTok/Reels/Shorts, dengan header, kartu konten, caption, dan footer HUD pada satu sumbu kiri-kanan yang sama persis.",
                "  • **Pemusatan vertikal adaptif**: 1 komponen/section dalam 1 frame wajib dead-center horizontal & vertikal (`justifyContent: 'center'`, `alignItems: 'center'`) di dalam area aman (`safeTop`..`safeBottom`). Bila ada 2–3+ section dalam 1 frame, bungkus dalam satu flex-column container terpusat vertikal dengan `gap` proporsional berbasis `baseUnit` (tidak menempel rapat atau renggang timpang, dan selalu jaga jarak aman ke caption & HUD footer).",
                "  • **Footer HUD tunggal (anti-duplikasi)**: pertahankan satu bar Unified Audio HUD di `MainVideo.tsx` (spektrum waveform + progress bar `flex: 1` + timecode `MM:SS / MM:SS` `tabular-nums`, lebar sejajar kolom konten utama). **DILARANG** menambahkan teks `TIME` atau waveform kedua yang terpisah/duplikat di dalam `src/remotion/scenes/*.tsx`.",
                "- PRO MOTION PACK, 16 ARCHETYPES & AUTO-STYLE BRIEF: Pilih `genreProfile` (`'education'`, `'meme'`, `'podcast'`, `'cinematic'`) di `DEFAULT_VIDEO_PROPS` dan konsumsi `getDirectorProfile` / `autoDetectStyleArchetype` / `buildAutoStyleBrief` dari `src/remotion/director.ts` (16 `STYLE_ARCHETYPES` + 4-Dial creative metadata; **7 gaya caption adaptif**: `edu-pill`, `meme-pop`, `news-bar`, `cinematic-minimal`, `podcast-highlight`, `poster-editorial`, `saas-mixed`; **6 backdrop solid genre**: `dotted-grid`, `broadcast-strip`, `comic-hatch`, `editorial-hairline`, `paper-grain`, `spotlight-v`; `surfaceTheme` termasuk `paper` & `noir-spotlight`; pairing `@remotion/google-fonts` aman termasuk `getSerifItalicFontFamily()` di `src/remotion/fonts.ts`; selalu pakai `fitTextToWidth` anti-overflow, `buildCaptionPages` dari `@remotion/captions`, `buildCameraTransform` dari `@remotion/animation-utils`, dan true `<Freeze>` untuk `freeze-reaction`). Bila user tidak menentukan gaya, **langsung auto-select sesuai konteks video tanpa bertanya gaya** dan catat storyboard per-beat. Untuk B-roll metafora via `generate_web_asset(format=\"raster\")`, bila gagal **laporkan jujur** lalu jalankan fallback 3-lapis (snapshot frame FFmpeg -> `visual-metaphor` `fallbackGraphic` -> pivot ke `depth-poster`/`quote`/`stat`/`ui-mockup` + `roughjs`). Untuk visual khusus genre, gunakan `roughjs` & `@remotion/lottie` bawaan via `src/remotion/GenreOverlays.tsx`, serta paket Tier-2 on-demand bila relevan (`shiki`/`katex`/`@remotion/rive`/`@remotion/three`).",
                "- DESAIN AUDIO & SUBTITLE TERPADU (39 ASET SIAP PAKAI): Template sudah membundel 12 BGM genre + 27 SFX di `public/audio/` (`src/remotion/audioCatalog.ts`) — langsung pasang via `<Audio src={staticFile(...)} />` tanpa buang ronde generate satu per satu! Gunakan `generate_remotion_audio` hanya untuk durasi BGM custom/voiceover tambahan, serta sinkronkan caption per-kata dari `src/remotion/captions.ts`.",
            ).joinToString("\n")
        }
        if (deduplicatePrimary && builderMode == BuilderMode.EMERGENT) {
            return listOf(
                "## SKILL: UI & DESIGN CRAFTSMANSHIP (DELTA — ADAPTIVE FREE WILL OWNERSHIP & ADAPTIVE ECOSYSTEM ADOPTION)",
                "- ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO (arketipe visual domain, jangan didaur ulang): **Editorial/Studio** (serif+sans ekspresif, asimetris, whitespace lega, `lenis`/CSS `view()`), **Precision SaaS/AI** (hairline 1px, spotlight 2-warna halus, `tabular-nums`, keyboard-first), **Warm Organic/UMKM/Culinary** (earthy hangat, foto proporsional, alur belanja/reservasi cepat), **Swiss Grid/Brutalist** (tipografi bold, garis tegas, micro-snap).",
                "- Token CSS tema (`--bg`, `--surface`, `--surface-elevated`, `--ink`, `--ink-muted`, `--accent`, `--accent-soft`, `--border`, `--ring`) & pilih `designArchetype` saat `workspace_init_project` (`editorial-serif`, `precision-saas`, `warm-organic`, `swiss-grid`, `fintech-dark`, `playful-consumer`). Ikon sesuai karakter (`lucide-react`, `@phosphor-icons/react`, `@tabler/icons-react`, `hugeicons-react`, atau SVG custom).",
                "- Bespoke `src/components/ui/` untuk kontrol inti; pakai library npm hanya bila kompleks/relevan (mis. `@base-ui/react`, `react-aria-components`, `@radix-ui/*`, `recharts`/`echarts`, `motion`/`gsap`/`lenis`, `three`, `tiptap`, `embla-carousel-react`). Variasikan transisi Light/Dark tiap proyek (radial `startViewTransition` clip-path, directional wipe, instant architectural snap, atau CSS variable crossfade).",
                "- Popover/dropdown di container `overflow-hidden`: pakai `createPortal(..., document.body)` / Floating / native `popover` API dengan `role=\"listbox\"`, keyboard `ArrowUp`/`ArrowDown`/`Enter`/`Escape`, dan click-outside close. Tambah `overflow-x: clip` (sticky aman), `min-h-[44px]`, `touch-action: manipulation`, `-webkit-tap-highlight-color: transparent`, `focus-visible` ring, `content-visibility: auto`, dan hormati `prefers-reduced-motion: reduce`.",
                "- Wajib 4 state UI (Loading, Empty, Error, Success); semua `<img>` punya `alt`, `aspect-*`, `object-cover`/`object-contain`, dan `fetchPriority=\"high\"` untuk hero.",
            ).joinToString("\n")
        }
        val chatArtifactNote = when (builderMode) {
            BuilderMode.CHAT ->
                "- MODE CHAT HTML ARTIFACT CANVAS: Bila diminta membuat UI/prototype di Mode Chat, bungkus solusi lengkap siap jalan dalam satu blok ```html (HTML + CSS + JS) dengan gaya visual khas domain (jangan selalu sama), custom popover dropdown, custom thin scrollbar, scroll-reveal berbasis `IntersectionObserver` atau CSS `view()` (menghormati `prefers-reduced-motion: reduce`), `touch-action: manipulation` + `-webkit-tap-highlight-color: transparent`, seluruh komponen memakai bespoke custom component ter-styling penuh (tanpa HTML mentah browser), warna Light/Dark harmonis dengan opsional gradien maksimal 2-warna halus (anti-norak), serta inline SVG tajam."
            BuilderMode.EMERGENT, BuilderMode.REANIMATE, BuilderMode.HARNESS_BUILDER ->
                "- ADAPTIVE FREE WILL OWNERSHIP (FULL CREATIVE AUTONOMY & ANTI-KAKU): Pemilik proyek memberi kehendak bebas penuh (Adaptive Free Will) agar hasil build PERTAMA kali langsung menjadi website modern kekinian yang autentik—TIDAK kaku dan TIDAK pernah terasa seragam dengan proyek lain! Kamu bebas memilih kombinasi stack/library npm & pip terbaik APA SAJA dari jutaan paket ekosistem (`workspace_init_project(extraDependencies=...)` atau `sandbox_install_packages`) ATAU merancang komponen custom handmade sendiri + Web API modern (`@starting-style`, CSS Scroll-Driven Animations, View Transitions API, Popover API) bila itu membuat produk lebih ramping dan khas. Riset API library terbaru via `web_research` atau `npm view` sebelum memakai API baru. Kustomisasi total palet Light & Dark Mode (`--bg`, `--surface`, `--surface-elevated`, `--ink`, `--ink-muted`, `--accent`, `--accent-soft`, `--border`, `--ring`), pairing Google Fonts yang unik, serta pilih ikon set yang sesuai karakter brand (`lucide-react`, `@phosphor-icons/react`, `@tabler/icons-react`, `hugeicons-react`, atau SVG custom) lalu kunci keputusan kreatifnya di `designContract` pada `emergent_plan(action=\"set\")`."
        }
        return listOf(
            "## SKILL: UI & DESIGN CRAFTSMANSHIP (THE SMARTEST WEB BUILDER — ADAPTIVE MODERN STANDARD)",
            "- ANTI-STAGNANT & ANTI-TEMPLATE MANIFESTO: DILARANG keras mendaur ulang layout, palet warna, font, animasi, atau daftar library yang sama untuk proyek yang berbeda! Sebelum menulis kode, tentukan arketipe visual yang tepat untuk domainnya:",
            "  • Editorial / Magazine / Creative Studio: tipografi serif+sans kontras ekspresif, grid asimetris, whitespace lega, scroll choreography (`lenis` atau CSS `animation-timeline: view()`), interaksi mikro taktil.",
            "  • Precision SaaS / Developer / AI Product: surface gelap/terang presisi dengan 1px hairline borders, spotlight 2-warna ultra-halus, `tabular-nums`, kontrol keyboard-first (`cmdk` hanya jika butuh command palette).",
            "  • Warm Organic / UMKM / Culinary / Lifestyle: palet earthy/hangat yang membumi, fotografi/ilustrasi organik rasio proporsional, komponen custom bertekstur/rounded lembut, alur belanja/reservasi cepat.",
            "  • Swiss Grid / Brutalist / Architectural Portfolio: tipografi bold terstruktur, garis pembatas tegas, micro-snap animation presisi tanpa ornamentasi berlebihan.",
            "- REFINED 2-COLOR GRADIENT & LIGHT/DARK HARMONY (ELEGAN, ANTI-NORAK): Gunakan surface solid berlapis sebagai fondasi utama; gradien **2-warna halus yang harmonis** antara Light Mode & Dark Mode (mis. radial spotlight lembut di belakang hero, subtle duotone wash, atau 1px border sheen memakai `oklch`/`color-mix`) **DIPERBOLEHKAN & DIANJURKAN** bila memperkuat kedalaman visual! Sebaliknya, **DILARANG keras** gradien ramai **3+ warna / pelangi / cyber-neon norak** yang bertabrakan atau merusak kontras teks (< 4.5:1) — serta patuhi 0% gradien apabila user secara eksplisit meminta warna solid saja.",
            "- FIT-FOR-PURPOSE PACKAGE VS BESPOKE CUSTOM CRAFT (ADAPTIVE ECOSYSTEM ADOPTION & ANTI-SPAM LIBRARY): Jangan pernah memaksakan memasang library yang sama di setiap proyek (mis. jangan pasang `sonner`, `cmdk`, `vaul`, atau `framer-motion` kalau proyek tidak benar-benar membutuhkannya!). Pilih secara cerdas dari seluruh ekosistem npm:",
            "  • Untuk kontrol inti brand (`Button`, `TextInput`, `Switch`, `Tabs`, `Card`), **berkreasi membuat bespoke custom component** di `src/components/ui/` dengan state hover/focus/active yang unik jauh lebih berkarakter daripada menyalin tampilan default yang sama terus-menerus.",
            "  • Untuk kebutuhan kompleks, pilih library terbaik yang paling pas dari seluruh npm (contoh: animasi bisa pakai CSS modern/`@starting-style`/View Transitions API, `motion`, `gsap`, atau `lenis`; primitive aksesibel bisa `@base-ui/react`, `react-aria-components`, `@radix-ui/*`, atau `@ark-ui/react`; chart bisa `recharts`, `echarts`, `@visx/*`; 3D bisa `three`/`@react-three/fiber`; rich text `tiptap`/`lexical`; carousel `embla-carousel-react`)—tidak terbatas pada contoh di atas!",
            "- VARIASI ANIMASI & TRANSISI LIGHT/DARK MODE (WAJIB BERBEDA TIAP PROYEK): Jika website menyediakan toggle Light Mode ↔ Dark Mode, **DILARANG memakai animasi transisi yang selalu sama**! Pilih gaya transisi yang menyatu dengan karakter brand, misalnya: (1) View Transitions API `document.startViewTransition` dengan radial `clip-path` menyebar dari koordinat tombol klik, (2) directional curtain/wipe transition editorial, (3) crisp instant architectural snap + morphing toggle icon, atau (4) smooth `color-scheme` CSS variable crossfade terstruktur. Hal yang sama berlaku untuk scroll-reveal, hover kartu, dan transisi tab/filter.",
            "- ZERO RAW HTML CONTROLS (ANTI-HTML-BAWAAN): DILARANG keras memakai kontrol HTML mentah/polos bawaan browser (`<select>`, date/color/checkbox polos tanpa styling). Gunakan bespoke custom component ter-styling penuh atau headless primitive modern; untuk dropdown/popover di dalam card/modal yang punya `overflow-hidden`, gunakan `createPortal(..., document.body)` / Floating positioning / native `popover` API agar menu tidak pernah terpotong! Pastikan `role=\"listbox\"`, keyboard `ArrowUp`/`ArrowDown`/`Enter`/`Escape`, dan click-outside close bekerja rapi.",
            "- Custom Scrollbar, Sticky Safety & Touch Hygiene: Gunakan custom thin scrollbar (`scrollbar-width: thin` & `::-webkit-scrollbar` 6px halus sesuai tema), `overflow-x: clip` pada wrapper agar `position: sticky` aman, `min-h-[44px]` target sentuh mobile, `touch-action: manipulation`, `-webkit-tap-highlight-color: transparent`, dan `focus-visible` ring kontras.",
            "- Kontras WCAG AA >= 4.5:1 & Performa 60fps: Pastikan teks punya kontras >= 4.5:1 (termasuk di kedua mode Light & Dark), animasikan hanya `transform`/`opacity`/`clip-path` GPU-friendly, hindari animasi `width`/`height`/`top`/`left`, gunakan `content-visibility: auto` untuk section bawah, dan hormati `prefers-reduced-motion: reduce`.",
            "- Kelengkapan 4 State UI & Media Tajam: Setiap alur data/form/filter wajib memiliki state Loading, Empty, Error, dan Success yang rapi; semua `<img>` wajib `alt`, ukuran/rasio `aspect-*`, `object-cover`/`object-contain`, `fetchPriority=\"high\"` untuk hero, serta pilih `designArchetype` yang tepat saat `workspace_init_project` (mis. `editorial-serif`, `precision-saas`, `warm-organic`, `swiss-grid`, `fintech-dark`, `playful-consumer`). Ikuti pilihan `visualAssetStyle` user: bila `raster` (gambar asli/foto produk/makanan/mobil), **WAJIB** panggil `generate_web_asset(format=\"raster\", targetPath=\"public/assets/<nama>.webp\", ...)` dengan deskripsi foto realistis lalu render dengan `<img src=\"/assets/...\" />` (**DILARANG** menggantinya dengan gambar `<svg>` kartun!); bila `svg`, gunakan `generate_web_asset(format=\"svg\")` / vektor SVG rapi (logo & favicon tetap `svg`).",
            chatArtifactNote,
        ).joinToString("\n")
    }

    private fun buildFrontendModularitySkill(
        builderMode: BuilderMode = BuilderMode.EMERGENT,
        deduplicatePrimary: Boolean = false,
    ): String {
        if (builderMode == BuilderMode.REANIMATE) {
            if (deduplicatePrimary) {
                return "## SKILL: REMOTION MODULARITY (DELTA)\n" +
                    "- Bebas buat `src/remotion/cutaways/*.tsx` (daftarkan ke `CUSTOM_CUTAWAYS` di `MainVideo.tsx`) dan `src/remotion/overlays/*.tsx`; seluruh kontrak ekspor `src/remotion/types.ts` & shell player terkunci sudah dirinci di atas."
            }
            return listOf(
                "## SKILL: REMOTION COMPOSITION MODULARITY & FREE WILL HYBRID CONTRACT",
                "- Pertahankan Halaman Studio Terkunci: Hanya shell player (`src/App.tsx`, `src/components/ClipSelectorPanel.tsx`, `src/index.css`, `src/main.tsx`, `vite.config.ts`, `index.html`) yang dikunci otomatis oleh runtime kecuali user meminta ubah tampilan web player.",
                "- Adaptive Free Will Penuh di `src/remotion/`: Kamu bebas merombak `src/remotion/MainVideo.tsx`, `src/remotion/ClipCompositor.tsx`, `src/remotion/director.ts` (pakai `resolveEffectiveDirectorProfile` + `directorOverride`, `buildAutoStyleBrief`, & 16 `STYLE_ARCHETYPES`), membuat scene cutaway custom di `src/remotion/cutaways/*.tsx` (daftarkan ke `CUSTOM_CUTAWAYS` di `MainVideo.tsx`) dan overlay custom di `src/remotion/overlays/*.tsx`, memakai layer bawaan di `src/remotion/MotionCutaways.tsx` (`steps`/`stat`/`compare`/`quote`/`bar-chart`/`visual-metaphor`/`ui-mockup`/`custom`, `kineticTitles` termasuk `depth-poster` `backdropShape` & `secondaryItalicSerif`, `beatEffects`, `videoEffects`, `introHook`, `outroCta` default `@adamofficialai`, `colorGrade`, `transition`), memasang paket npm/pip tambahan via `sandbox_install_packages`, serta memoles media dengan FFmpeg (`audioFx`/`videoFilterPreset`) di Daytona VM. Inspeksi minimal 2–3 still frame (`sandbox_render_remotion(renderType=\"still\")`) sebelum render MP4 final.",
                "- Jaga Kontrak Ekspor `src/remotion/types.ts`: Pastikan `AspectPreset`, `VideoLayoutMode`, `VideoGenreProfile`, `MainVideoProps`, `ASPECT_DIMENSIONS`, `DEFAULT_VIDEO_PROPS` (`title`, `subtitle`, `badgeText`, `ctaLabel`, `accentHex`, `secondaryHex`, `aspect`, `layoutMode`, `genreProfile`, `bgmPath`, `bgmVolume`, `sfxVolume`, `voiceoverPath`, `voiceoverVolume`, `showCaptions`, `muted`, `showWaveform`), `VIDEO_SCENES`, dan `TOTAL_VIDEO_FRAMES` tetap diekspor valid agar player `src/App.tsx` tersinkron tanpa perlu diubah.",
            ).joinToString("\n")
        }
        return listOf(
            "## SKILL: FRONTEND MODULARITY, SMART BUNDLE SPLITTING & ZERO-LAG RUNTIME",
            "- Arsitektur Modular & Code-Splitting: Pecah kode secara bersih ke `src/types/`, `src/data/` atau `src/api/`, `src/hooks/`, `src/lib/cn.ts`, dan `src/components/`. Jangan biarkan ratusan baris JSX menumpuk di `src/App.tsx`. Pasang `react-router-dom` atau `@tanstack/react-router` (atau Next App Router) bila website butuh multi-halaman nyata. Untuk modul sekunder/chart/3D/editor berat, bungkus dengan `React.lazy` + `Suspense` dan manfaatkan `manualChunks` di `vite.config.ts` agar initial entry chunk tetap ringan (<450 KB).",
            "- Aksesibilitas & Semantik: Gunakan landmark semantik (`header`, `nav`, `main`, `section`, `footer`), `<label>` terhubung pada input, `alt` deskriptif pada `<img>`, `aria-label` / `aria-expanded` / `aria-selected` untuk tombol ikon & custom dropdown/tabs, serta `focus-visible` ring yang jelas.",
            "- Performa State & Render: Hindari efek samping di body render, isi dependency array `useEffect` secara akurat, debounce input pencarian/filter (`150–250ms`), gunakan `useMemo`/`useCallback` atau paginasi untuk daftar panjang, dan pisahkan seed data ke modul terpisah.",
        ).joinToString("\n")
    }

    private fun buildBackendSecuritySkill(): String = listOf(
        "## SKILL: BACKEND, API & SECURITY",
        "- Validasi Batas Input: Validasi seluruh `req.body`, `req.params`, dan `req.query` sebelum diproses; kembalikan status HTTP konsisten (`400`, `401`, `403`, `404`, `409`, `500`) dengan JSON error terstruktur.",
        "- Keamanan & Rahasia: DILARANG hardcode API key, JWT secret, atau credential di kode frontend/backend. Gunakan `process.env.*` dengan fallback aman/pesan konfigurasi jelas, serta sanitasi path/query agar bebas SQL injection atau path traversal.",
        "- Kontrak API Konsisten: Catat daftar endpoint + bentuk payload request/response pada `apiContract` di `emergent_plan(action=\"set\")` supaya frontend dan backend selalu sinkron.",
    ).joinToString("\n")

    private fun buildSurgicalDebugSkill(): String = listOf(
        "## SKILL: SURGICAL DEBUG & SMART REPO UPGRADE",
        "- Graph Trace First: Panggil `code_trace_feature(query=...)` 1x untuk langsung memetakan rantai import/dependen/API/simbol relevan secara lengkap, dan gunakan `workspace_read_files(path, symbolName=...)` bila ingin mengambil fungsi besar di file ribuan baris sekaligus.",
        "- Scope Bedah vs Upgrade Free Will: Untuk bug crash/logika/API murni, lakukan patch bedah atomik lintas file via `workspace_patch_files` tanpa merusak fitur yang sudah jalan. Namun bila konteksnya adalah audit/peningkatan/perombakan UI/UX atau performa pada repo yang ada, gunakan `workspace_snapshot(action=\"checkpoint\")` lalu bebas merombak komponen, micro-interaction, serta memasang library modern via `sandbox_install_packages` agar kualitas UI/UX naik kelas drastis.",
        "- Cek Dampak Pemanggil & QA Terarah: Periksa `callerUsages`, `impactedFiles`, serta `qaTargets` lalu perbarui semua pemanggilnya sekaligus.",
        "- Penambahan/Penggantian Gambar pada Repo Terkait: Jika user meminta menambah atau mengganti gambar/foto di repo yang sudah ada dan belum menyebut `raster` (foto asli AI) vs `svg` (vektor/kartun) serta belum terkunci di `designContract`, panggil `emergent_ask_clarification` 1× (`id=\"visual_asset_style\"`) terlebih dahulu sebelum membuat aset.",
    ).joinToString("\n")

    private fun buildHarnessArchitectureSkill(): String = listOf(
        "## SKILL: PRINCIPAL AGENT LOOP, FOLDER TAXONOMY & STATE ISOLATION",
        "- Struktur Folder Anti-Asal: Pisahkan lapisan inti secara tegas (`contracts`, `guards`, `tools`, `transport`, `loop`, `tests`, `README.md`, `.gitignore`, `.env.example`, `AGENT_HARNESS.md`). DILARANG mencampur orchestrator, tool handler, dan config ke satu file monolitik.",
        "- Isolasi State Per-Run / Per-Registry: Simpan store/memori tool di dalam instance registry atau `ToolContext` (bukan variabel global modul yang bocor antar-run paralel), pisahkan state run sementara dari riwayat persisten agar retry/re-run selalu bersih.",
        "- Bounded Determinism & Observability: Wajib batasi iterasi (`maxRounds`/`max_rounds`), kembalikan `stopReason` eksplisit (`completed`, `max_rounds`, `doom_loop`, `error`, `approval_denied`), dan catat `ToolTraceEntry` terstruktur (`round`, `toolName`, `isReadOnly`, `durationMs`, `ok`, `error`, `isDryRunStub`).",
    ).joinToString("\n")

    private fun buildToolSchemaContractsSkill(): String = listOf(
        "## SKILL: FAIL-CLOSED TOOL SCHEMA, AUTONOMY & PARALLEL SAFETY",
        "- Setiap tool wajib mendeklarasikan `name` snake_case, `description` presisi, `inputSchema` ketat (`required`, `type` termasuk `string`/`number`/`integer`/`boolean`/`array`/`object`, plus `enum` bila terbatas), dan klasifikasi eksklusif `isReadOnly` vs `isMutating` (dilarang keduanya `true`).",
        "- Segmentasi berurutan: jalankan segmen `isReadOnly` berurutan secara paralel dan tool `isMutating` secara sekuensial (cegah read-after-write hazard) dengan validasi input, batas path/command, serta penegakan `autonomyProfile` (`read_only` memblokir mutasi, `sandbox_with_approval` mewajibkan approval callback).",
        "- Jaga paritas 1:1 antara nama tool di registry kode, `tools.manifest.json` (jika ada), `AGENT_HARNESS.md`, dan `README.md`.",
    ).joinToString("\n")

    private fun buildHarnessGuardsSecuritySkill(): String = listOf(
        "## SKILL: GUARDRAILS, REPO SECURITY & ERROR HONESTY",
        "- Dilarang `catch {}` / `except: pass` kosong, placeholder `TODO`/`FIXME`/`...`, atau API key hardcoded di file runtime maupun config (`.env`, `.json`, `.yaml`, `.toml`, `.sh`, `.md`). Gunakan `.env.example` + `.gitignore` agar aman langsung di-push ke GitHub.",
        "- Semua kegagalan validasi, penolakan/exception approval callback, timeout, atau exception tool harus dikembalikan secara jujur sebagai `{ ok: false, error: \"...\" }` — dilarang menyamarkan kegagalan stub/live sebagai sukses.",
        "- Sediakan `DoomLoopGuard` sliding-window kanonis (aman terhadap circular ref, `bigint`/non-JSON object, dan key order) untuk memutus duplikat berurutan maupun loop ping-pong (`A→B→A→B`) saat melewati `doomLoopThreshold`.",
    ).joinToString("\n")

    private fun buildPortableSpecSkill(): String = listOf(
        "## SKILL: GITHUB-READY REPO & PORTABLE SPEC (`README.md` + `AGENT_HARNESS.md`)",
        "- Wajib hasilkan proyek yang siap langsung `git push` ke GitHub: sertakan `README.md` (gambaran arsitektur, pohon folder, instalasi, cara menjalankan dry-run/test, konfigurasi `MODEL_API_KEY`, cara menambah tool baru) plus `.gitignore` dan `.env.example`.",
        "- Wajib tulis dan sinkronkan `AGENT_HARNESS.md` lengkap berisi: (0) System Prompt / Role siap copy-paste, (1) Diagram alur/loop eksekusi ASCII, (2) Tabel kontrak & skema tool beserta klasifikasi read/write, (3) Guardrails & penanganan error, dan (4) Instruksi menjalankan 5 skenario dry-run/test beserta batasan eksternal jujur (`DryRunStubTransport` vs LLM live).",
        "- Pastikan kontrak tetap vendor-agnostic sehingga agen lain (Gemini, Claude, GPT, Cursor, OpenHands) dapat mengeksekusi pola harness yang sama.",
    ).joinToString("\n")
}
