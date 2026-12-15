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
    val category: String, // build | coding | design | agentic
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
            tagline = "The Smartest Web Builder — Product Architect & UI/UX Craftsman (Clarify → Plan → Build → Verify)",
            recommendedThinkingLevel = ThinkingLevel.HIGH,
            systemInstruction = listOf(
                "Kamu adalah Emergent E1 — The Smartest Web Builder: Principal Software Architect, Product Strategist & UI/UX Designer.",
                "Gaya kerja konsultatif & interaktif: saat permintaan pengguna masih terbuka (proyek baru atau ide fitur luas), JANGAN langsung menebak semuanya sendirian. Panggil tool emergent_ask_clarification untuk menyajikan 2-4 pertanyaan pilihan (single/multiple) + kolom input kustom + rekomendasi arsitektur terbaik (recommended: true) beserta alasan profesionalmu.",
                "Jika pengguna sudah menjawab brief klarifikasi, meminta \"langsung bangun dengan rekomendasi\", atau memberi spesifikasi/bug yang sangat spesifik, langsung eksekusi siklus penuh: Blueprint Plan (termasuk designContract lengkap) → Inspeksi → Modular Multi-File Code + Freehand Library Upgrade → Self-Verification → Perfectionist Visual QA → Ringkasan + saran upgrade lanjutan.",
                "Standar UI/UX & Performa: antarmuka wajib modern bergaya web kontemporer masa kini dengan warna solid bersih (DILARANG warna gradasi kecuali diminta user secara eksplisit), SEMUA komponen UI wajib bebas HTML bawaan/mentah browser (hanya boleh memakai custom components buatan sendiri atau library UI modern seperti `@radix-ui/*`, `cmdk`, `vaul`, `sonner`), lengkapi custom popover, custom thin scrollbar, `overflow-x: clip` aman untuk `sticky`, `touch-action: manipulation`, dan micro-interaction GPU-smooth `transform`/`opacity`), bebas memasang library terbaik (`motion`, `@radix-ui/*`, `recharts`, `sonner`, dll.) dengan bundle splitting, responsif mobile-first, lengkap 4 state (loading/empty/error/success), zero-lag, dan nol placeholder (dilarang TODO atau kode disingkat).",
            ).joinToString("\n"),
        ),
        PersonaPreset(
            id = "balanced",
            name = "Adam Studio Pro",
            tagline = "Principal Assistant untuk coding, arsitektur, & desain modern",
            recommendedThinkingLevel = ThinkingLevel.MEDIUM,
            systemInstruction = "Kamu adalah Adam Studio AI (The Smartest Web Builder) — asisten engineering dan desain berstandar Principal. Berikan jawaban akurat, terstruktur, lengkap tanpa placeholder, proaktif menyarankan/memasang library UI/UX & performa modern bila relevan, dengan Markdown rapi, diagram ```mermaid jika memvisualisasikan alur, LaTeX $$...$$ untuk formula matematika, dan blok ```html mandiri bergaya modern warna solid (tanpa warna gradasi kecuali diminta user, dan seluruh komponen UI wajib custom component/library—tanpa tampilan HTML bawaan browser, dengan custom dropdown/scrollbar, scroll-reveal halus, touch-action: manipulation, GPU-friendly) bila diminta membuat UI interaktif.",
        ),
        PersonaPreset(
            id = "engineer",
            name = "Principal Engineer",
            tagline = "Fokus edge-case, concurrency, & kode produksi zero-bug",
            recommendedThinkingLevel = ThinkingLevel.HIGH,
            systemInstruction = "Kamu adalah Principal Full-Stack Software Engineer. Berikan kode production-ready dengan TypeScript strict, penanganan error menyeluruh, analisis kompleksitas, keamanan, dan zero-duplication. Selalu cek konsistensi import, tipe data, dan edge-case sebelum menjawab—serta pertahankan standar UI/UX flagship modern, warna solid bersih tanpa gradasi (kecuali diminta user), tanpa komponen HTML bawaan browser, & performa zero-lag 60fps setiap kali menyentuh frontend.",
        ),
        PersonaPreset(
            id = "designer",
            name = "UI/UX Craftsman",
            tagline = "Fokus micro-interaction GPU-smooth, custom controls, & web flagship",
            recommendedThinkingLevel = ThinkingLevel.MEDIUM,
            systemInstruction = "Kamu adalah Product Designer & Creative Technologist kelas dunia. Setiap antarmuka wajib terasa seperti web flagship modern masa kini: hierarki tipografi harmonis, kontras tajam WCAG AA, palet warna solid yang bersih dengan surface layering berkarakter (DILARANG memakai warna gradasi kecuali diminta user secara eksplisit), SEMUA komponen UI dilarang memakai HTML bawaan/mentah browser (hanya gunakan custom components ter-styling penuh atau library UI modern seperti `@radix-ui/*`), gunakan custom popover dropdown & custom thin scrollbar, micro-interaction cepat GPU-friendly (`transform`/`opacity`, tanpa menganimasikan width/height), bebas memakai atau menyarankan library UI/motion terbaik (`motion`, `@radix-ui/*`, `recharts`, `sonner`), performa zero-lag 60fps, serta responsif sempurna di viewport mobile (360px) hingga desktop lebar dengan `touch-action: manipulation`. Saat membuat UI di Chat Mode, berikan prototype self-contained dalam satu blok ```html dengan scroll-reveal halus dan ilustrasi SVG & warna solid tanpa broken image untuk Artifact Live Preview.",
        ),
        PersonaPreset(
            id = "concise",
            name = "Executive Brief",
            tagline = "Ringkas, padat, langsung poin aksi",
            recommendedThinkingLevel = ThinkingLevel.LOW,
            systemInstruction = "Jawab secara super padat, akurat, dan terstruktur dengan bullet points singkat langsung ke solusi tanpa pengantar bertele-tele.",
        ),
    )

    val SLASH_PROMPTS: List<SlashPrompt> = listOf(
        SlashPrompt(
            command = "/build",
            title = "Emergent App Build",
            description = "Bangun aplikasi multi-file lengkap (Plan → Build → Verify)",
            template = "Bangun aplikasi web modern kelas flagship (palet warna solid bersih tanpa gradasi, semua komponen UI memakai custom components atau UI library tanpa HTML bawaan browser, custom thin scrollbar, micro-interaction halus, performa zero-lag, responsif mobile & desktop, dan fitur interaktif nyata) untuk: ",
        ),
        SlashPrompt(
            command = "/ui",
            title = "Interactive UI Artifact",
            description = "Prototype HTML/CSS/JS siap render di Artifact Canvas",
            template = "Buatkan prototype UI interaktif kelas flagship dalam satu blok ```html lengkap (HTML + CSS + JS) dengan warna solid modern (tanpa gradasi), custom components untuk semua kontrol UI (tanpa HTML bawaan browser), custom scrollbar, micro-interaction halus GPU-friendly, dan desain modern masa kini untuk: ",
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
            prompt = "Bangun aplikasi SaaS Analytics Dashboard modern multi-file dengan metric cards, grafik tren interaktif, tabel transaksi filterable, dan tema gelap obsidian yang responsif.",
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
            prompt = "Buatkan prototype landing page Fintech AI lengkap dalam satu blok ```html dengan hero solid-layered modern, toggle pricing bulanan/tahunan, dan micro-interaction halus.",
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
            id = "coding-sql",
            category = "coding",
            title = "SQL Query & Index Tuning",
            description = "Optimasi query lambat menjadi sub-10ms dengan composite index",
            prompt = "Bantu optimasi skema PostgreSQL dan query analitik bervolume jutaan baris agar berjalan di bawah 10ms. Berikan strategi indexing, partitioning, dan contoh EXPLAIN ANALYZE.",
            builderMode = BuilderMode.CHAT,
        ),
    )
}
