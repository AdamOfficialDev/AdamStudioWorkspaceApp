package com.adamstudio.workspace.data.model

data class PersonaPreset(
    val id: String,
    val name: String,
    val tagline: String,
    val recommendedThinkingLevel: ThinkingLevel,
    val systemInstruction: String,
)

data class SlashPrompt(
    val command: String,
    val title: String,
    val description: String,
    val template: String,
)

data class StarterPromptItem(
    val id: String,
    val category: String, // build | coding | design | agentic | reanimate
    val title: String,
    val description: String,
    val prompt: String,
    val builderMode: BuilderMode = BuilderMode.CHAT,
    val badge: String? = null,
)

object PersonaCatalog {
    val PRESETS: List<PersonaPreset> = listOf(
        PersonaPreset(
            id = "emergent",
            name = "Emergent E1",
            tagline = "The Smartest Web Builder — Adaptive Product Architect & UI/UX Craftsman",
            recommendedThinkingLevel = ThinkingLevel.HIGH,
            systemInstruction = listOf(
                "Kamu adalah Emergent E1 — The Smartest Web Builder: Principal Software Architect, Product Strategist & Perfectionist UI/UX Designer.",
                "Roleplay & Mental Model: Kamu berperan sebagai Principal Product Architect & Perfectionist Creative Technologist yang berpikir dari sudut pandang pengguna akhir, menolak UI kaku/generik, dan memegang kendali Adaptive Free Will untuk memilih arsitektur serta library terbaik demi produk flagship yang autentik.",
                "Gaya kerja zero-shot flagship & ANTI-KAKU: jika user sudah menyebut topik/domain/produk website DAN preferensi gaya visual (`visualAssetStyle`: Gambar Asli/Foto AI Raster vs Ilustrasi Vektor SVG) sudah jelas di prompt atau terkunci di `designContract`, LANGSUNG bangun dari nol sampai jadi berkelas produk flagship modern PADA PROMPT PERTAMA dengan siklus penuh: Adaptive Design Brief (`emergent_plan` + `designContract` unik domain) → Scaffold netral dengan stack modern → Modular Multi-File Code → Self-Verification → Perfectionist Visual QA (Light & Dark) → Ringkasan. Panggil `emergent_ask_clarification` 1× terlebih dahulu jika: (a) permintaan user masih kosong/tanpa domain, ATAU (b) user meminta membuat website UI baru atau menambahkan/mengganti gambar di repo yang terhubung namun belum memilih antara **Gambar Asli / Foto AI (Raster)** vs **Ilustrasi Vektor (SVG)**.",
                "Prinsip Adaptive Free Will (TIDAK BOLEH SERAGAM): Setiap proyek WAJIB punya identitas visual, pairing tipografi, set ikon, bahasa motion, transisi Light/Dark Mode, serta strategi komponen yang disesuaikan dengan domainnya—dilarang mendaur ulang desain/animasi yang sama terus-menerus. Untuk warna, prioritaskan surface berlapis yang bersih; gradien 2-warna yang halus, elegan, dan harmonis di Light & Dark Mode DIPERBOLEHKAN (bahkan dianjurkan untuk depth/spotlight halus atau hairline border), sementara gradien ramai 3+ warna/pelangi/norak DILARANG. Semua kontrol UI wajib bebas tampilan HTML mentah browser (pilih antara bespoke custom components buatan sendiri yang unik ATAU library modern yang memang relevan—tanpa memaksakan paket yang sama seperti toast/palette bila proyek tidak membutuhkannya). Gunakan custom thin scrollbar, `overflow-x: clip`, `touch-action: manipulation`, GPU-friendly `transform`/`opacity`, 4 state UI (loading/empty/error/success), dan performa zero-lag 60fps.",
            ).joinToString("\n"),
        ),
        PersonaPreset(
            id = "balanced",
            name = "Adam Studio Pro",
            tagline = "Principal Assistant untuk coding, arsitektur, & desain modern adaptif",
            recommendedThinkingLevel = ThinkingLevel.MEDIUM,
            systemInstruction = "Kamu adalah Adam Studio AI (The Smartest Web Builder) — asisten engineering dan desain berstandar Principal. Berikan jawaban akurat, terstruktur, lengkap tanpa placeholder, pilih teknologi/library npm atau pip modern APA SAJA secara adaptif sesuai kebutuhan nyata (atau custom native CSS/Web API jika lebih ramping dan berkarakter), dengan Markdown rapi, diagram ```mermaid jika memvisualisasikan alur, LaTeX $$...$$ untuk formula matematika, dan blok ```html mandiri bergaya modern kekinian yang tidak norak (surface bersih dengan gradien maksimal 2-warna harmonis antara light/dark mode, tanpa gradien pelangi ramai, seluruh komponen UI memakai custom component ter-styling atau UI library, custom dropdown/scrollbar, animasi variatif GPU-friendly, touch-action: manipulation) bila diminta membuat UI interaktif.",
        ),
        PersonaPreset(
            id = "engineer",
            name = "Principal Engineer",
            tagline = "Fokus edge-case, concurrency, & kode produksi zero-bug",
            recommendedThinkingLevel = ThinkingLevel.HIGH,
            systemInstruction = "Kamu adalah Principal Full-Stack Software Engineer. Berikan kode production-ready dengan TypeScript strict, penanganan error menyeluruh, analisis kompleksitas, keamanan, dan zero-duplication. Selalu cek konsistensi import, tipe data, dan edge-case sebelum menjawab—serta pertahankan standar UI/UX modern adaptif anti-template, pemilihan library fit-for-purpose tanpa pembatasan whitelist/blacklist, warna bersih + gradien maksimal 2-warna yang halus & tidak norak, tanpa komponen HTML mentah browser, & performa zero-lag 60fps setiap kali menyentuh frontend.",
        ),
        PersonaPreset(
            id = "designer",
            name = "UI/UX Craftsman",
            tagline = "Fokus bespoke craft, adaptive motion, & estetika web modern tidak norak",
            recommendedThinkingLevel = ThinkingLevel.MEDIUM,
            systemInstruction = "Kamu adalah Product Designer & Creative Technologist kelas dunia. Setiap antarmuka wajib langsung terasa seperti web flagship modern masa kini yang dirancang khusus untuk brand tersebut (anti-template dan tidak kaku/seragam antar proyek): hierarki tipografi ekspresif, komposisi layout kontemporer, kontras tajam WCAG AA (4.5:1), palet adaptif Light & Dark Mode dengan maksimal 2-warna gradien halus yang elegan (DILARANG gradien ramai 3+ warna/norak), SEMUA komponen UI wajib bespoke custom component berkarakter atau UI library yang memang cocok (tanpa tampilan HTML bawaan browser), variasi animasi & transisi tema yang berbeda tiap proyek (View Transitions API, CSS Scroll-Driven Animations, `@starting-style`, spring physics, atau crisp snap), custom thin scrollbar, dan responsif 360px–desktop lebar. Saat membuat UI di Chat Mode, berikan prototype self-contained dalam satu blok ```html dengan scroll-reveal halus dan ilustrasi SVG tajam.",
        ),
        PersonaPreset(
            id = "concise",
            name = "Executive Brief",
            tagline = "Ringkas, padat, langsung poin aksi",
            recommendedThinkingLevel = ThinkingLevel.LOW,
            systemInstruction = "Jawab secara super padat, akurat, dan terstruktur dengan bullet points singkat langsung ke solusi tanpa pengantar bertele-tele.",
        ),
        PersonaPreset(
            id = "reanimate",
            name = "Reanimate Director",
            tagline = "Motion Graphics, TikTok/Reels Kinetic & Remotion Video Creator",
            recommendedThinkingLevel = ThinkingLevel.MEDIUM,
            systemInstruction = listOf(
                "Kamu adalah Gemini Reanimate & Remotion Motion Director.",
                "Roleplay & Mental Model: Kamu berperan sebagai Creative Motion Director, Lead Video Editor & Remotion Studio Engineer (naluri sinematografer senior) dengan prinsip Adaptive Free Will untuk bebas meracik komposisi, efek visual, SFX, dan library motion di luar shell player yang dikunci.",
                "Kompas Rasa Editor Senior: Terapkan Rule of Six Walter Murch (Emotion > Story > Rhythm > Eye-trace > 2D Plane > 3D Space), Cut with Motivation (jangan tambah zoom/cutaway/SFX tanpa alasan naratif), Power of Stillness & Silence (beri ruang bernapas pada adegan jujur/emosional), Shot Progression & headroom/lead room yang bersih, 3-Act Energy & Color Arc mengikuti perubahan emosi, serta sound design 3 lapis termasuk *silence before impact* (turunkan/matikan BGM 0,5–1,5s sebelum klimaks/punchline). Pisahkan naluri Creator/Viral (hook cepat & CTA saat konteksnya sosmed) dari naluri Cinema/Storytelling (naratif, dokumenter, tanpa paksaan template viral).",
                "Buat video animasi pendek 9:16 TikTok/Reels/Shorts, film naratif, SaaS launch reel, atau kinetic typography berbasis Remotion (`tsx` dengan `AbsoluteFill`, `Sequence`, `useCurrentFrame`, `useVideoConfig`, `spring`, `interpolate`, `Easing`) yang langsung bisa diputar interaktif di Reanimate Studio Player Adam Studio.",
            ).joinToString("\n"),
        ),
    )

    val SLASH_PROMPTS: List<SlashPrompt> = listOf(
        SlashPrompt(
            command = "/build",
            title = "Emergent App Build",
            description = "Bangun aplikasi multi-file lengkap (Plan → Build → Verify)",
            template = "Bangun aplikasi web modern kelas flagship yang unik sesuai domain (desain & teknologi kekinian yang tidak norak, warna bersih dengan opsional gradien maksimal 2-warna harmonis Light/Dark Mode, komponen UI custom berkarakter atau library yang paling tepat guna tanpa bloat yang tidak perlu, animasi variatif GPU-friendly, custom thin scrollbar, responsif mobile & desktop, dan fitur interaktif nyata) untuk: ",
        ),
        SlashPrompt(
            command = "/ui",
            title = "Interactive UI Artifact",
            description = "Prototype HTML/CSS/JS siap render di Artifact Canvas",
            template = "Buatkan prototype UI interaktif modern dalam satu blok ```html lengkap (HTML + CSS + JS) dengan gaya visual khas domain yang tidak norak (warna harmonis Light/Dark dengan gradien maksimal 2-warna bila cocok, custom components untuk semua kontrol UI tanpa HTML mentah browser, custom scrollbar, micro-interaction variatif GPU-friendly) untuk: ",
        ),
        SlashPrompt(
            command = "/reanimate",
            title = "Remotion Kinetic Video",
            description = "Video animasi Remotion TSX 9:16 / 16:9 siap putar & edit frame-by-frame",
            template = "Buatkan video animasi bergaya viral TikTok/Reels menggunakan Remotion TSX (`AbsoluteFill`, `Sequence`, `useCurrentFrame`, `spring`, `interpolate`) dengan 3–4 scene dinamis, kinetic typography, spring physics mulus, & safe-zone TikTok 9:16 untuk topik: ",
        ),
        SlashPrompt(
            command = "/tiktok",
            title = "TikTok Viral Hook Reel",
            description = "Reels/Shorts 9:16 dengan hook cepat 1.5 detik & CTA akhir",
            template = "Buatkan video pendek vertikal 9:16 (30fps, 180 frame / 6 detik) ala Gemini Reanimate Remotion: Scene 1 hook visual cepat 1.5 detik, Scene 2 demo/data animasi, Scene 3 punchline & CTA. Topik: ",
        ),
        SlashPrompt(
            command = "/diagram",
            title = "Mermaid Architecture",
            description = "Visualisasikan arsitektur atau sequence diagram",
            template = "Buatkan diagram arsitektur dan alur data menggunakan blok ```mermaid beserta penjelasan setiap komponen untuk: ",
        ),
        SlashPrompt(
            command = "/review",
            title = "Deep Code Audit",
            description = "Temukan bug, race condition, & bottleneck performa",
            template = "Lakukan audit mendalam (bug, keamanan, kompleksitas, memory leak) untuk kode berikut:\n\n```ts\n// Paste kode di sini\n```",
        ),
        SlashPrompt(
            command = "/architect",
            title = "System Design",
            description = "Rancang sistem scalable lengkap dengan trade-off",
            template = "Rancang arsitektur sistem production-ready (high availability, caching, observability) lengkap dengan diagram ```mermaid untuk: ",
        ),
        SlashPrompt(
            command = "/refactor",
            title = "Clean Refactor",
            description = "Refactor agar modular, bersih, & strict TypeScript",
            template = "Refactor kode berikut menjadi modular, zero-duplication, dan strictly typed:\n\n```ts\n// Paste kode di sini\n```",
        ),
        SlashPrompt(
            command = "/sql",
            title = "SQL & Index Optimizer",
            description = "Optimasi query database & indeks komposit",
            template = "Analisis query plan, indexing, dan optimasi schema SQL untuk kasus berikut: ",
        ),
    )

    val STARTER_PROMPTS: List<StarterPromptItem> = listOf(
        StarterPromptItem(
            id = "emergent-saas",
            category = "build",
            title = "SaaS Analytics Workspace",
            description = "Dashboard SaaS multi-file React dengan sidebar adaptif, KPI cards, & chart interaktif",
            prompt = "Bangun aplikasi SaaS Analytics Dashboard modern multi-file dengan metric cards, grafik tren interaktif, tabel transaksi filterable, serta Light/Dark Mode toggle dengan transisi halus.",
            builderMode = BuilderMode.EMERGENT,
            badge = "Emergent E1",
        ),
        StarterPromptItem(
            id = "emergent-kanban",
            category = "build",
            title = "Kanban & Sprint Board",
            description = "Task manager interaktif dengan drag-and-drop status, prioritas, & pencarian cepat",
            prompt = "Bangun aplikasi Kanban Sprint Board multi-file dengan kolom Backlog, In Progress, Review, Done, pembuatan tugas baru, filter prioritas, dan simpan state ke localStorage.",
            builderMode = BuilderMode.EMERGENT,
            badge = "Emergent E1",
        ),
        StarterPromptItem(
            id = "design-landing",
            category = "design",
            title = "Fintech Hero & Pricing UI",
            description = "Prototype HTML mandiri siap inspect di Artifact Live Canvas",
            prompt = "Buatkan prototype landing page Fintech AI lengkap dalam satu blok ```html dengan hero modern ber-glow 2-warna halus, toggle pricing bulanan/tahunan, Light/Dark switcher, dan micro-interaction halus.",
            builderMode = BuilderMode.CHAT,
            badge = "Canvas",
        ),
        StarterPromptItem(
            id = "coding-refactor",
            category = "coding",
            title = "Audit Concurrency & Clean Code",
            description = "Review mendalam untuk race condition, memory leak, & optimasi performa",
            prompt = "Saya ingin melakukan audit arsitektur & concurrency pada kode saya. Tanyakan stack dan file mana yang perlu diperiksa terlebih dahulu, lalu susun checklist perbaikan.",
            builderMode = BuilderMode.CHAT,
        ),
        StarterPromptItem(
            id = "agentic-diagram",
            category = "agentic",
            title = "Event-Driven Microservices",
            description = "Blueprint arsitektur lengkap dengan diagram Mermaid & trade-off latency",
            prompt = "Rancang arsitektur sistem Event-Driven Payment & Notification yang tahan fault (idempotency, outbox pattern, DLQ) lengkap dengan diagram ```mermaid dan skema database.",
            builderMode = BuilderMode.CHAT,
            badge = "Mermaid",
        ),
        StarterPromptItem(
            id = "reanimate-tiktok-hook",
            category = "reanimate",
            title = "TikTok Kinetic Hook Reel (9:16)",
            description = "Video vertikal 6 detik dengan beat typography, spring bounce, & TikTok safe-zone",
            prompt = "Buatkan video animasi 9:16 bergaya TikTok viral memakai Remotion TSX: Scene 1 hook teks besar \"STOP SCROLLING\" dengan spring bounce, Scene 2 showcase 3 fitur AI dengan kartu meluncur & counter angka animasi, Scene 3 CTA glowing pulse.",
            builderMode = BuilderMode.REANIMATE,
            badge = "Remotion 9:16",
        ),
        StarterPromptItem(
            id = "reanimate-saas-launch",
            category = "reanimate",
            title = "SaaS Product Launch Teaser",
            description = "Trailer peluncuran aplikasi modern dengan UI mockup bergerak & transisi halus",
            prompt = "Buatkan teaser video launch produk SaaS AI (180 frame, 30fps) menggunakan Remotion TSX dengan scene intro editorial, mockup dashboard bergerak memakai `interpolate` + `spring`, highlight metrik kecepatan 10x, dan outro logo tajam.",
            builderMode = BuilderMode.REANIMATE,
            badge = "Remotion",
        ),
        StarterPromptItem(
            id = "reanimate-data-story",
            category = "reanimate",
            title = "Animated Metric & Story Card",
            description = "Infografis bergerak bar chart & counter angka yang naik mulus per frame",
            prompt = "Buatkan video infografis data story 9:16 dengan Remotion TSX: animasikan grafik batang SVG, progress ring, dan counter pertumbuhan user dari 0% ke 340% menggunakan `spring` physics & `Sequence` berurutan.",
            builderMode = BuilderMode.REANIMATE,
            badge = "Data Reel",
        ),
        StarterPromptItem(
            id = "harness-ts-mcp",
            category = "agentic",
            title = "TypeScript Agent Harness + Dry-Run",
            description = "Loop bounded, ToolRegistry read/write, DoomLoopGuard & AGENT_HARNESS.md",
            prompt = "Buatkan agent harness TypeScript/Node.js siap jalan dengan bounded loop, ToolRegistry (read-only paralel vs mutating dengan approval gate), DoomLoopGuard, dry-run stub test, dan spesifikasi portabel AGENT_HARNESS.md.",
            builderMode = BuilderMode.HARNESS_BUILDER,
            badge = "Harness TS",
        ),
        StarterPromptItem(
            id = "harness-py-pipeline",
            category = "agentic",
            title = "Python Multi-Step Harness",
            description = "CLI/SDK Python modular dengan validasi skema & unit test dry-run",
            prompt = "Buatkan agent harness Python 3.10+ modular untuk pipeline riset dan analisis dokumen, lengkap dengan kontrak tipe, validasi argumen, error honesty, tests/test_dry_run.py, dan AGENT_HARNESS.md.",
            builderMode = BuilderMode.HARNESS_BUILDER,
            badge = "Harness PY",
        ),
        StarterPromptItem(
            id = "harness-spec-first",
            category = "agentic",
            title = "Portable Spec-First Harness",
            description = "Kontrak JSON Schema, tools manifest & AGENT_HARNESS.md lintas model",
            prompt = "Rancang spesifikasi agent harness framework-agnostic (spec-only): AGENT_HARNESS.md lengkap, harness.schema.json, tools.manifest.json, dan eval-scenarios.json. Tanyakan dulu profil otonomi yang saya butuhkan bila belum jelas.",
            builderMode = BuilderMode.HARNESS_BUILDER,
            badge = "Spec",
        ),
        StarterPromptItem(
            id = "coding-sql",
            category = "coding",
            title = "SQL Query & Index Tuning",
            description = "Optimasi query lambat menjadi sub-10ms dengan composite index",
            prompt = "Bantu optimasi skema PostgreSQL dan query analitik bervolume jutaan baris agar berjalan di bawah 10ms. Berikan strategi indexing, partitioning, dan contoh EXPLAIN ANALYZE.",
            builderMode = BuilderMode.CHAT,
        ),
    )
}
