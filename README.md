# ⚡ Adam Studio Workspace

<p align="center">
  <strong>🚀 Personal All-in-One Android AI Studio, Autonomous App Builder, Agent Harness Architect, Motion Video Director &amp; Universal MCP Hub</strong>
</p>

<p align="center">
  Kotlin &bull; Jetpack Compose M3 &bull; Direct Gemini SSE &bull; 🔌 Remote MCP (Composio / Zapier / Custom) &bull; 🛠️ Emergent E1 &bull; 🧩 Harness Builder &bull; 🎬 Reanimate &amp; Video Clipper &bull; ☁️ Daytona Cloud VM &bull; 🐙 GitHub &amp; JGit &bull; 🔐 Tink AES-256-GCM
</p>

<p align="center">
  <img alt="Platform" src="https://img.shields.io/badge/Android-API%2026%E2%80%9336-3DDC84?style=flat-square&logo=android&logoColor=white" />
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.3.20-7F52FF?style=flat-square&logo=kotlin&logoColor=white" />
  <img alt="Compose" src="https://img.shields.io/badge/Jetpack%20Compose-BOM%202026.03.01-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" />
  <img alt="Tests" src="https://img.shields.io/badge/Unit%20%26%20Robolectric-543%20passed-10B981?style=flat-square" />
  <img alt="Security" src="https://img.shields.io/badge/Secrets-Tink%20AES--256--GCM-F59E0B?style=flat-square" />
</p>

---

Halo! Selamat datang di **Adam Studio Workspace** 👋 — bukan cuma aplikasi chat AI biasa, tapi **markas kerja serba ada langsung dari HP Android**! Mulai dari ngobrol santai, riset web, bikin website/aplikasi multi-file full-stack, edit & klip video pakai Remotion + AI Video Clipper, kelola repo GitHub & VM Cloud, sampai **nyambung ke Gmail, Google Sheets, YouTube, Canva, Notion, dan server dokumentasi lewat Remote MCP**.

> 💡 **Zero `.env` ribet di HP!** Semua API key, token, endpoint proxy, preferensi model, persona, tema, dan konektor MCP diatur **langsung dari dalam aplikasi** lalu dikunci rapat pakai **Google Tink AES-256-GCM + Android Keystore** (plus proteksi sidik jari / PIN lewat `BiometricPrompt`). Jadi kamu cukup install APK, tempel key seperlunya, *gas jalan*! 🏎️

---

## 🗺️ Daftar Isi

1. [🔑 Cheat-Sheet API Key & Kredensial (Wajib Simpan!)](#-cheat-sheet-api-key--kredensial-wajib-simpan)
2. [🎯 4 Mode Kerja Utama](#-4-mode-kerja-utama)
3. [✨ Fitur Lengkap dari 0 sampai 1000](#-fitur-lengkap-dari-0-sampai-1000)
   - [1. Direct Gemini SSE Engine & Multi-Key Pool](#1--direct-gemini-sse-engine--multi-key-pool)
   - [2. Connectors (Universal Remote MCP Hub)](#2--connectors-universal-remote-mcp-hub)
   - [3. Emergent E1 — Autonomous Multi-File App Builder](#3--emergent-e1--autonomous-multi-file-app-builder)
   - [4. Harness Builder — Principal Agent Systems Architect](#4--harness-builder--principal-agent-systems-architect)
   - [5. Reanimate Studio — Remotion Motion Graphics & AI Video Clipper](#5--reanimate-studio--remotion-motion-graphics--ai-video-clipper)
   - [6. Sub-Agent Specialist & Parallel Harness](#6--sub-agent-specialist--parallel-harness)
   - [7. Daytona Cloud VM Sandbox, Hosting & Cloudflare Tunnel](#7--daytona-cloud-vm-sandbox-hosting--cloudflare-tunnel)
   - [8. GitHub Connector, Smart Push & Local JGit Snapshots](#8--github-connector-smart-push--local-jgit-snapshots)
   - [9. Interactive Artifact Live Canvas & Visual Element Targeter](#9--interactive-artifact-live-canvas--visual-element-targeter)
   - [10. Context Memory Manager, Backup & Universal Chat Importer](#10--context-memory-manager-backup--universal-chat-importer)
   - [11. Multimodal Input, Voice Audio & Background Resilience](#11--multimodal-input-voice-audio--background-resilience)
   - [12. Tema Studio, Kerapatan UI & Adaptive Layout](#12--tema-studio-kerapatan-ui--adaptive-layout)
4. [🔄 Alur Kerja (Workflow) End-to-End](#-alur-kerja-workflow-end-to-end)
5. [🧠 Katalog Model, Persona & Slash Commands](#-katalog-model-persona--slash-commands)
6. [🛡️ Keamanan, Enkripsi & Izin Android](#️-keamanan-enkripsi--izin-android)
7. [⚙️ Peta In-App Settings (5 Tab)](#️-peta-in-app-settings-5-tab)
8. [🏗️ Arsitektur Sistem & Modular Layering](#️-arsitektur-sistem--modular-layering)
9. [📂 Struktur Direktori Proyek](#-struktur-direktori-proyek)
10. [🧰 Tech Stack & Dependensi](#-tech-stack--dependensi)
11. [🛠️ Build Lokal, Signing & CI/CD GitHub Actions](#️-build-lokal-signing--cicd-github-actions)
12. [🧪 Testing & Verifikasi](#-testing--verifikasi)

---

## 🔑 Cheat-Sheet API Key & Kredensial (Wajib Simpan!)

Suatu saat lupa harus nyiapin API key apa aja? Cukup buka tabel ini! 👇

### 1. API Key di Dalam Aplikasi (Settings & Connectors)

| Layanan / Key | Status | Format / Default | Diisi di Mana? | Dipakai Untuk Apa? |
| :--- | :---: | :--- | :--- | :--- |
| **Gemini API Key** *(bisa banyak key sekaligus!)* | **Wajib** *(kecuali Demo Mode)* | `AIzaSy...` *(1 baris / koma per key)* | **Settings → Koneksi → Gemini API Key Pool** | Otak utama AI: chat SSE, Emergent builder, Reanimate, generate gambar, TTS, transkripsi audio WAV, AI commit msg, ringkas memori |
| **Gemini API Base URL** | Opsional | Default: `https://generativelanguage.googleapis.com` | **Settings → Koneksi** | Redirect ke reverse proxy / gateway HTTPS atau `http://localhost` / `http://127.0.0.1` |
| **GitHub Personal Access Token (PAT)** | Opsional | `ghp_...` atau `github_pat_...` | **Settings → Koneksi → GitHub & Daytona** | Konek repo, browse/pin file ke konteks, clone hingga 1.500 file ke workspace/VM, Smart Diff Push + AI Conventional Commits |
| **Daytona API Key** | Opsional | `dtn_...` | **Settings → Koneksi → GitHub & Daytona** | Cloud VM Sandbox: compile & Live Preview React/Vite/Next.js, terminal cloud, install npm/pip, Playwright E2E/screenshot QA, **AI Video Clipper** (FFmpeg/Whisper/PySceneDetect/MediaPipe), & render MP4 Remotion |
| **Daytona API URL** | Opsional | Default: `https://app.daytona.io/api` | **Settings → Koneksi → GitHub & Daytona** | Endpoint server Daytona (bisa diganti kalau self-host) |
| **Cloudflare Named Tunnel Token** | Opsional | `eyJhIjoi...` | **Settings → Koneksi → GitHub & Daytona** | Domain publik stabil dari Cloudflare Zero Trust (menggantikan `trycloudflare.com`). Ada toggle fallback SSH tunnel otomatis (`localhost.run` / `pinggy`) |
| **Public Hostname Domain Tunnel** | Opsional | `https://app.domainanda.com` | **Settings → Koneksi → GitHub & Daytona** | URL publik pasangan Cloudflare Named Tunnel Token |
| **Composio API Key** *(preset MCP)* | Opsional | `ak_...` (`x-api-key`) atau `ck_...` (`x-consumer-api-key`) | **Hub → Connectors (MCP) → Composio** | 1 pintu buat **Gmail, Google Sheets, YouTube, Canva, Notion, Slack, GitHub, Figma, dll.** via `https://connect.composio.dev/mcp` |
| **Zapier MCP Bearer Token** *(preset MCP)* | Opsional | Bearer token | **Hub → Connectors (MCP) → Zapier MCP** | Konek ke workflow & aksi Zapier lewat `https://mcp.zapier.com/api/v1/connect` |
| **Custom Remote MCP Token / Header** | Opsional | `Bearer` / `x-api-key` / `x-consumer-api-key` / `Custom Header` / **`Tanpa Auth`** | **Hub → Connectors (MCP) → Custom MCP** | Konek ke **server Remote Streamable HTTP MCP apa pun** — termasuk **MCP dokumentasi website publik** (pilih `Tanpa Auth`!) |

> 🆘 **Biar nggak bingung beda header auth MCP:**
> - **`x-api-key`**: header standar untuk API key project Composio (biasanya diawali `ak_...`).
> - **`x-consumer-api-key`**: header khusus key consumer/connect Composio (biasanya diawali `ck_...`).
> - **`Bearer Token`**: otomatis dikirim sebagai `Authorization: Bearer <token>` (dipakai Zapier MCP & kebanyakan SaaS modern).
> - **`Custom Header`**: bebas tentukan nama header sendiri (mis. `x-tenant-key`).
> - **`Tanpa Auth`**: untuk MCP publik tanpa login (contoh: server MCP dokumentasi website).

### 2. GitHub Actions Secrets (Khusus Build Release APK CI/CD)

Kalau kamu fork/push ke GitHub dan mau tanda tangan Release APK pakai keystore pribadimu:

| Nama Secret | Wajib? | Fungsi |
| :--- | :---: | :--- |
| `RELEASE_KEYSTORE_BASE64` | Opsional | File `release.keystore` dalam format Base64 (kalau kosong, CI otomatis pakai `debug.keystore.base64` bawaan proyek biar tanda tangan tetap konsisten!) |
| `RELEASE_KEYSTORE_PASSWORD` | Opsional | Password keystore (default fallback: `adamstudio`) |
| `RELEASE_KEY_ALIAS` | Opsional | Alias key di keystore (default fallback: `adamstudio`) |
| `RELEASE_KEY_PASSWORD` | Opsional | Password alias key (default fallback: `adamstudio`) |

---

## 🎯 4 Mode Kerja Utama

Pilih mode langsung dari **Welcome Screen** (grid 2×2), **Composer**, atau **Command Palette** sesuai misi kamu:

| Mode | Cocok Untuk Apa? | Cara Kerja Singkat |
| :--- | :--- | :--- |
| **💬 Chat** | Diskusi cepat, belajar, audit kode, diagram Mermaid, rumus LaTeX, prototype UI 1 file, & panggil tool MCP (Gmail/Sheets/Docs) | Streaming SSE langsung + Artifact Live Canvas + Grounding Google Search/URL Context + MCP tools |
| **🛠️ Emergent (`EMERGENT`)** | Bangun website / web app multi-file dari nol, edit repo GitHub, full-stack + QA visual otomatis | Roleplay *Principal Product Architect & Creative Technologist* (Adaptive Free Will): `Clarify → Plan → Scaffold → Multi-File Code → Verify → Visual QA (Light/Dark) → Ringkasan` |
| **🧩 Harness Builder (`HARNESS_BUILDER`, aksen Amber · `HRN`)** | Rancang, bangun, & uji **agent harness** siap produksi & siap-push GitHub (TypeScript, Python, atau Spec-Only) | Roleplay *Principal Agent Systems Engineer*: `Clarify Stack/Otonomi → Plan → Scaffold Modular → harnessAudit Statis → Dry-Run 5 Skenario VM → AGENT_HARNESS.md & README.md` |
| **🎬 Reanimate (`REANIMATE`)** | Bikin video motion graphics TikTok/Reels/Shorts/Launch Reel berbasis **Remotion TSX** & **AI Video Clipper** dari video mentah | Roleplay *Creative Motion Director & Lead Video Editor* (Adaptive Free Will): Locked Player Shell + `src/remotion/*` + audio/voiceover TTS + FFmpeg/Whisper/MediaPipe + render MP4 H.264 |

---

## ✨ Fitur Lengkap dari 0 sampai 1000

### 1. ⚡ Direct Gemini SSE Engine & Multi-Key Pool
- **Direct SSE Streaming Real-Time**: Nembak langsung ke `:streamGenerateContent?alt=sse` tanpa backend perantara. Lengkap dengan metrik **TTFT** (*Time To First Token*), durasi *thinking*, kecepatan `tokens/sec`, dan estimasi biaya USD per model.
- **Multi-Key Pool Rotation & Sticky Failover**: Masukkan puluhan API key Gemini sekaligus (pisahkan dengan baris baru, koma, atau titik koma). Kalau satu key kena HTTP `429` (`rate_limit` / `quota_exhausted`), `503` (`overload`), atau `billing_limit`, mesin otomatis pindah ke key berikutnya dengan **cooldown per-model**.
- **Probe Keys & Reset Cooldown**: Uji kesehatan semua key lewat tombol **Probe Keys** (`:countTokens`) atau bersihkan cooldown 1-ketuk di Settings.
- **Tiered Model Routing (Hemat Token!)**: Opsional mengarahkan tugas ringan (eksplorasi repo sub-agent & ringkas konteks) ke model *Fast* (`gemini-3.8-flash`), sementara otak utama tetap pakai model flagship!
- **Auto-Fallback & Auto-Continue**: Pindah otomatis ke model cadangan saat *overload* dan lanjut otomatis kalau stream terputus atau kena error sementara (batas retry bisa diatur).
- **Google Search Grounding & URL Context**: Cek info terbaru dari web beserta sitasi sumbernya.
- **Thinking Level Control**: Atur level reasoning `Off`, `Minimal`, `Low`, `Medium`, `High` — otomatis disesuaikan dengan kapabilitas model yang dipilih.
- **Demo Mode Offline**: Mau pamer atau coba tampilan tanpa API key? Aktifkan **Demo Mode** buat simulasi streaming SSE, timeline Emergent, dan preview HTML instan!

---

### 2. 🔌 Connectors (Universal Remote MCP Hub)
Fitur yang bikin Adam Studio benar-benar **all-in-one** layaknya workspace masa depan!

- **Multi-Konektor Aktif Bersamaan**: Pasang **Composio**, **Zapier MCP**, dan beberapa **Custom MCP** (termasuk MCP dokumentasi website publik!) dalam waktu bersamaan. Nama tool dibuat deterministik & unik (`mcp_<nama>_<hash>`, maks 64 karakter) sehingga **nggak pernah bentrok**.
- **3 Preset Siap Pakai**:
  - **Composio** (`https://connect.composio.dev/mcp`) — *Gmail, Google Sheets, Google Drive, Docs, Calendar, YouTube, Canva, Notion, Slack, GitHub, Linear, Figma, Discord, Telegram*, dan ribuan app lainnya lewat OAuth di dashboard Composio.
  - **Zapier MCP** (`https://mcp.zapier.com/api/v1/connect`) — pakai Bearer token dari zapier.com/mcp.
  - **Custom MCP** — server **Remote Streamable HTTP** (`https://...` / `http://...`) bebas, termasuk yang publik (`Tanpa Auth`).
- **Protokol MCP Modern (`2025-03-26`)**:
  - Mendukung respons `application/json` **dan** `text/event-stream` (SSE).
  - Negosiasi sesi `Mcp-Session-Id`, pagination cursor `tools/list` (hingga 200 tool terdeteksi per server), dan **1× auto re-initialize** kalau sesi kadaluwarsa (`HTTP 404` / expired session).
  - Validasi respons ketat: stream SSE yang putus di tengah notifikasi tanpa hasil yang cocok akan gagal secara jujur (nggak diam-diam dianggap sukses kosong!).
- **Keamanan & Persetujuan Aksi Tulis (Human-in-the-Loop)**:
  - Tool **READ** otomatis jalan paralel (`READ_PARALLEL`) tanpa ganggu kamu.
  - Tool **ACTION** / mutasi (atau konservatif jika tidak ada anotasi `readOnlyHint`) akan memunculkan **Modal Konfirmasi Premium** lengkap dengan header radial glow, nama layanan & aksi yang manusiawi (*Gmail · Send Email*), kartu parameter *key-value* + toggle **Ringkas / JSON**, serta peringatan khusus untuk **meta-tool gateway** seperti `COMPOSIO_MULTI_EXECUTE_TOOL`.
  - **3 Pilihan Keputusan**: **`Izinkan Sekali`**, **`Tolak`**, atau **`Selalu Izinkan`** (tersimpan permanen per tool di DataStore terpisah — tanpa race condition untuk pemanggilan beruntun!).
  - **Cabut/Aktifkan Auto-Izin 1-Ketuk**: Langsung di daftar tool lewat chip **`AUTO` / `Tanya dulu`**. Kalau URL server diubah, semua izin otomatis otomatis di-reset demi keamanan!
  - **Redaksi Secret Otomatis**: API key/token otomatis disensor menjadi `[REDACTED]` di pesan error, log, preview argumen, dan output tool.
- **Pencarian & Filter Cerdas + Hemat Token**:
  - Kalau satu konektor punya lebih dari 6 tool, muncul **kotak cari tool** dan filter cepat **`Semua` / `READ` / `ACTION` / `AUTO`**.
  - Batas jumlah tool aktif per konektor dapat dipilih cepat: **`12`**, **`24`** *(default)*, **`48`**, atau **`64` tools**.
- **Tersimpan Aman & Terpisah**: Kredensial konektor dienkripsi memakai `SecretVault` (`tink:v1:`) di DataStore khusus (`adam_studio_mcp_prefs`).

> ⚠️ **Catatan Batas Teknis MCP:**
> - Yang didukung adalah **Remote Streamable HTTP MCP** (URL). MCP lokal tipe **`stdio`** (`npx`/Python CLI) tidak bisa berjalan langsung di Android.
> - Login popup OAuth browser langsung di dalam aplikasi belum tersedia (untuk Composio/Zapier, hubungkan akun OAuth di dashboard mereka lalu tempel API key di sini).

---

### 3. 🛠️ Emergent E1 — Autonomous Multi-File App Builder
Bikin website atau aplikasi web multi-file berkelas *flagship* langsung dari prompt dengan roleplay **Principal Product Architect & Perfectionist Creative Technologist** (berprinsip *Adaptive Free Will*—bebas memilih stack, library, & desain adaptif tanpa template kaku)!

- **Siklus Otonom Terstruktur**: `Clarify → Plan → Scaffold → Build → Verify → Visual QA → Ringkasan`.
- **Smart Clarification Card (`emergent_ask_clarification`)**: Kalau domain belum jelas atau kamu belum memilih gaya visual (**Gambar Asli / Foto AI Raster** vs **Ilustrasi Vektor SVG**), agent tanya 1× pakai kartu pilihan interaktif sebelum nulis kode besar.
- **Live Plan Tracker (`EmergentPlanCard`)**: Pantau progres tiap task (`pending`, `in_progress`, `completed`, `failed`), kontrak desain, kontrak API, & stack.
- **Tool Suite Lengkap untuk Workspace & Code Intel**:
  - *Code Intel*: `code_trace_feature`, `code_locate`, `workspace_read_files`.
  - *Mutasi & Scaffolding*: `workspace_init_project`, `workspace_write_files`, `workspace_patch_files`, `workspace_verify_project`.
  - *Memori & Checkpoint*: `workspace_snapshot`, `project_memory` (menyimpan catatan arsitektur proyek lintas giliran).
  - *Aset Visual Kreatif*: `generate_web_asset` (bikin gambar raster AI atau SVG adaptif dengan model default *Nano Banana 2 Lite* / `gemini-3.1-flash-lite-image`).
- **Sora Code Editor + TextMate Grammar**: Editor kode native **Rosemoe Sora Editor** dengan syntax highlighting TextMate (`adam_obsidian.json`) untuk Kotlin, TypeScript/TSX, Python, HTML, CSS, JSON, Markdown, dan Shell.
- **Dual Preview Engine**:
  - **Static Offline Preview (`WebView`)**: Proyek HTML/CSS/JS/SVG/aset lokal langsung bisa di-preview tanpa butuh VM!
  - **Cloud Live Preview (`Daytona VM`)**: Proyek React/Vite/Next.js/full-stack dijalankan penuh di cloud server.
- **Ekspor ZIP, Diff, & Auto-Fix AI**: Jelajah tree file, rename/hapus/buat file, lihat unified diff, export jadi `.zip`, dan klik **Auto-Fix AI** saat ada error build/runtime.

---

### 4. 🧩 Harness Builder — Principal Agent Systems Architect
Mode khusus beraksen **Amber (`HRN`)** dengan roleplay **Principal Agent Systems Engineer** untuk membangun repositori *agent harness* yang bersih, modular, terdeterministik, dan siap langsung di-push ke GitHub!

- **Dual Output Wajib**:
  1. **Proyek Harness Runnable & Teruji Dry-Run** (`ts-agent-harness` TypeScript/Node.js, `python-agent-harness` Python 3.10+, atau stack lain sesuai permintaan).
  2. **Spesifikasi Portabel Lintas Model (`AGENT_HARNESS.md`) + `README.md` Siap-GitHub** (atau paket `spec-only-harness` lengkap dengan `harness.schema.json`, `tools.manifest.json`, dan `eval-scenarios.json`).
- **Clarify-First Target Stack & Otonomi**: Jika workspace baru belum punya manifest dan user belum menyebut stack, agent bertanya 1× (`harness_target_stack` & `harness_autonomy_profile`: `read_only`, `workspace_tools`, `sandbox_with_approval`) sebelum mulai scaffolding.
- **No-Slop Architecture & State Isolation**: Memaksa pemisahan modul bersih (`contracts`, `guards`, `tools`, `transport`, `loop`, `tests`), isolasi state per-registry/context (tanpa mutable global state yang bocor antar-run), pemisahan eksklusif `isReadOnly` vs `isMutating`, validasi skema ketat (`required`/`type`/`integer`/`enum`), observabilitas `durationMs` di trace, dan `DryRunStubTransport` yang jujur (`isDryRunStub = true`).
- **Audit Statis Deterministik (`HarnessSpecAuditGuard`)**: Dijalankan otomatis pada `workspace_verify_project(checkType="static" | "all")` untuk memeriksa 9 kontrak: keberadaan & kelengkapan `AGENT_HARNESS.md`, advisory `README.md` siap-GitHub, batas iterasi loop (`maxRounds`), registry & pemisahan R/W + skema, larangan `catch {}`/`except: pass` kosong, bebas API key hardcoded, bebas `TODO`/`FIXME`/`...`, adanya skrip dry-run/test, dan paritas nama tool.
- **Isolasi Gate Headless vs Web Dashboard**: Untuk harness CLI/SDK tanpa UI web, gate browser screenshot dan `sandbox_e2e_verify` otomatis dilewati sehingga fokus penuh pada `harnessAudit` + uji `checkType="test"` / dry-run 5 skenario (`happy path`, `validation error`, `read_only/approval denial`, `doom_loop`, `max_rounds`) di Daytona VM; jika harness meminta dashboard web, audit UI aktif otomatis.

#### 📖 Panduan Awam: Pilih Format / Mode Agent Harness Mana?

Singkatnya, **agent harness** adalah **"Buku SOP + Sistem Kerja"** agar AI bekerja rapi, terarah, aman, dan nggak ngarang. Saat memakai Mode **Harness Builder**, ada **3 pilihan format utama**:

| Format / Mode | Bahasa Gampangnya | Cocok Untuk Siapa? | Contoh Pemakaian Nyata | Isi File Utama |
| :--- | :--- | :--- | :--- | :--- |
| **`spec-only-harness`** *(Spec-Only / Dokumen Saja)* | **Buku SOP + aturan lengkap tanpa kode server.** Ringan, rapi, dan langsung bisa dibaca AI mana pun. | **Orang awam, non-coder, atau pengguna chat AI** yang mau langsung pakai hasilnya di **Claude AI (`claude.ai`)**, Gemini, ChatGPT, atau Cursor. | *"Bikin SOP & standar AI Website Builder buat toko UMKM"*, *"Bikin aturan AI copywriter iklan yang konsisten"*, atau *"Bikin standar review artikel SEO"*. | `AGENT_HARNESS.md`, `README.md`, `harness.schema.json`, `tools.manifest.json`, `eval-scenarios.json` |
| **`ts-agent-harness`** *(TypeScript / Node.js)* | **Buku SOP + mesin kode siap jalan (JavaScript/TypeScript)** untuk aplikasi web, API, atau bot Node.js. | Developer web/Node.js atau tim yang mau menjalankan agen otomatis di website, dashboard, bot Telegram/WhatsApp, atau server. | Agen pembuat laporan otomatis di backend Next.js/Express, bot triage GitHub issue, atau worker yang memanggil tool eksternal. | `AGENT_HARNESS.md`, `README.md`, `package.json`, `src/contracts.ts`, `src/guards.ts`, `src/tools.ts`, `src/transport.ts`, `src/loop.ts`, `src/dry-run.ts`, `.env.example` |
| **`python-agent-harness`** *(Python 3.10+)* | **Buku SOP + mesin kode siap jalan (Python)** untuk otomasi data, riset, AI workflow, atau backend Python. | Pengguna Python, tim data/AI, atau yang mau integrasi ke FastAPI, script otomasi, atau pipeline AI/ML. | Agen riset dokumen PDF otomatis, agen analisis spreadsheet & email harian, atau pipeline evaluasi prompt di server Python. | `AGENT_HARNESS.md`, `README.md`, `pyproject.toml`, `requirements.txt`, `harness/*.py`, `tests/test_dry_run.py`, `.env.example` |

> **Tips memilih cepat:** Kalau tujuan utamamu cuma mau **dipakai langsung di chat Claude AI (`claude.ai`), Gemini, atau ChatGPT tanpa ngoding**, pilih **`spec-only-harness`**. Kalau mau sekalian dibikinkan **mesin kode yang bisa dipasang ke server/aplikasi**, pilih **`ts-agent-harness`** atau **`python-agent-harness`**.

#### 🔐 Arti 3 Profil Otonomi (Seberapa Bebas AI Boleh Bertindak?)

- **`read_only` (Cuma Boleh Baca)** — AI hanya boleh membaca, mencari, dan menganalisis; dilarang mengubah/menghapus apa pun. Cocok untuk riset, audit, atau review aman.
- **`workspace_tools` (Boleh Bekerja di Area Proyek)** — AI boleh membaca sekaligus membuat/mengubah file di dalam ruang kerjanya tanpa bolak-balik minta izin tiap langkah. Cocok untuk workflow harian & prototyping.
- **`sandbox_with_approval` (Wajib Minta Izin Sebelum Mengubah)** — Untuk tindakan yang mengubah data/sistem, AI wajib meminta persetujuan manusia dulu; jika ditolak, AI bisa lanjut mencari cara lain (`continue`) atau langsung berhenti aman (`stop`). Cocok untuk tugas berisiko atau lingkungan produksi.

#### 🚀 Cara Memakai Hasil Agent Harness (Setelah Di-push ke GitHub)

1. **Dipakai di Claude AI (`claude.ai`) — Paling Gampang, Tanpa Ngoding**
   - Buka repo GitHub hasil build → cari file **`AGENT_HARNESS.md`**.
   - Buka **`claude.ai`** → buat **Project** baru (misal: *"Website Builder Gua"*).
   - **Upload** file `AGENT_HARNESS.md` ke **Project Knowledge** (atau copy-paste isinya ke **Project Instructions**). Jika ada `harness.schema.json` dan `tools.manifest.json`, boleh ikut di-upload.
   - Mulai chat biasa di dalam Project itu — Claude langsung bekerja mengikuti alur, aturan, dan standar kualitas dari harness kamu.
   - *(Catatan jujur: di chat `claude.ai` biasa, file kode TypeScript/Python tidak otomatis berjalan sendiri — Claude membaca aturan di `AGENT_HARNESS.md`.)*
2. **Dipakai di Gemini, ChatGPT, atau AI Chat Lain**
   - Pola yang sama: masukkan **`AGENT_HARNESS.md`** ke **Gems** (Gemini), **Custom GPT / Projects** (ChatGPT), atau instruksi sistem/awal chat.
3. **Dipakai sebagai Mesin Otomatis / Live App (TypeScript atau Python)**
   - Kode template sudah menyertakan **`DryRunStubTransport`** (`isDryRunStub = true`) khusus untuk tes/simulasi offline tanpa biaya API.
   - Untuk tersambung live ke Gemini / Claude / OpenAI API, tinggal hubungkan interface **`ModelTransport`** (`src/transport.ts` atau `harness/transport.py`) ke SDK provider pilihan dan isi **`MODEL_API_KEY`** lewat environment variable. Setelah itu mesin `runAgentLoop` / `run_agent_loop` bebas dijalankan di **CLI**, **backend API**, **Cloud Run / serverless**, **GitHub Actions**, maupun **web dashboard**.
   - Jika repo dibuka di **Claude Code** atau coding agent serupa, agen tersebut dapat membaca `AGENT_HARNESS.md` sekaligus menjalankan skrip & tes di dalam repo.

---

### 5. 🎬 Reanimate Studio — Remotion Motion Graphics & AI Video Clipper
Bikin video vertikal **9:16 TikTok / Reels / Shorts**, **16:9 launch teaser**, atau **klip otomatis dari video podcast/mentah** dengan roleplay **Creative Motion Director & Lead Video Editor** (berprinsip *Adaptive Free Will* pada seluruh komposisi `src/remotion/*`)! (Spesifikasi portabel lengkap ada di [`REANIMATE_AGENT_HARNESS.md`](REANIMATE_AGENT_HARNESS.md).)

- **Clarify-First `layoutMode`**: Untuk proyek video baru yang belum menyebut format, agent tanya 1× mau **`standard`** (*dead-center simetris*) atau **`social`** (*safe-zone TikTok/Reels/Shorts*).
- **Remotion 4 Interactive Web Player (`@remotion/player`)**: File shell player dikunci aman (`LOCKED_REANIMATE_SHELL_PATHS`) biar agent fokus membangun scene modular di `src/remotion/*`, `public/audio/*`, & `public/clips/*`.
- **Voiceover TTS, BGM & SFX (`generate_remotion_audio`)**: Buat narasi suara AI (**Gemini 3.8 Flash TTS**), background music, dan efek suara otomatis tersinkronisasi per frame.
- **AI Video Clipper Super Lengkap (`sandbox_video_clipper`)**:
  - Streaming upload video mentah hingga **200 MB** ke `$HOME/.adam-media` di Daytona VM.
  - **`probe`**: Cek metadata video + deteksi jeda hening dengan profil genre (`education`, `meme`, `podcast`, `cinematic`).
  - **`detect_scenes`**: Potongan adegan otomatis via **PySceneDetect**.
  - **`track_faces`**: Auto-reframe wajah dengan **MediaPipe** + EMA smoothing & deadzone anti-goyang.
  - **`analyze_audio_beats`**: Deteksi BPM, beat markers, & puncak energi audio (RMS).
  - **`transcribe`**: Transkrip per-kata via **faster-whisper** CPU (`tiny` / `base` / `small` / `medium` / `large-v3-turbo`) + opsi **AI Proofread Gemini** untuk membenahi nama, istilah, bahasa gaul, & tanda baca sambil mempertahankan timestamp presisi Whisper!
  - **`cut_clip`**: Jump-cut, buang jeda hening, normalisasi CFR 30fps / `-14 LUFS`, proxy preview ringan 480p, voice cleanup, speed factor (`0.25–4.0x`), audio FX (`radio-eq`, `dramatic-echo`, `podcast-warm`), color grade / 3D LUT `.cube` / look sinematik (`teal-orange-subtle`, `clean-editorial-warm`, `crisp-tech-cool`, `film-matte`), & filter visual (`bw-dramatic`, `sepia-vintage`, `high-contrast-news`).
  - **`precomposite_grid`**: Bikin split-screen grid 2–3 wajah pembicara langsung jadi 1 file MP4.
  - **`isolate_subject`**: Segmentasi subjek transparan `.webm` VP9 alpha (**MediaPipe Selfie Segmenter**) buat efek *Text Behind Subject*!
- **Render MP4 Nyata (`sandbox_render_remotion`)**: Render still frame QA atau video H.264 penuh langsung di VM & unduh lewat dialog **Remotion Render**.

---

### 6. 🧠 Sub-Agent Specialist & Parallel Harness
Arsitektur agent bukan cuma loop polos satu jalur — tapi **harness kelas produksi**:

- **5 Peran Sub-Agent (`delegate_sub_agent`)**:
  - `code_explorer` — jelajah repo & codebase besar.
  - `security_auditor` — audit keamanan & potensi celah.
  - `architect_planner` — rancang arsitektur & rencana teknis.
  - `qa_reviewer` — review kualitas kode & verifikasi proyek (otomatis berperan sebagai *Principal QA Reviewer* di Mode Harness Builder).
  - `worker_implementer` — implementasi kode modular secara terisolasi.
- **Parallel Segment Scheduler**: Tool read-only (termasuk MCP `READ`!) otomatis dijalankan paralel (`READ_PARALLEL`), delegasi worker independen bisa berjalan paralel (`WORKER_PARALLEL`), sementara operasi mutasi/VM berat tetap urut aman (`SEQUENTIAL`).
- **Guardrails Cerdas**:
  - `DoomLoopGuard` — cegah agent muter-muter memanggil tool yang gagal sama berulang-ulang.
  - `VerificationGateTracker` — jaga kualitas build, self-review/`harnessAudit`, test Python/Node, & screenshot QA (membedakan blocker wajib vs catatan visual ringan, dan melewati gate browser di harness headless).
  - `ReadCacheInvalidator` & `WorkingScratchpad` — cache pembacaan cerdas yang otomatis di-invalidate saat file berubah.
  - `PreFlightCodeAnalyzer` & `SkillRouter` — routing instruksi spesifik domain otomatis.
  - **Web Research Service (`web_research`)** — pencarian dokumentasi & fetch konten URL terstruktur.
- **Agent Run Inspector Sheet**: Pantau log tiap putaran, tool trace, durasi, diff baris, & attempt log langsung dari UI.

---

### 7. ☁️ Daytona Cloud VM Sandbox, Hosting & Cloudflare Tunnel
- **Provisioning & Reuse Otomatis**: Kelola sandbox VM berbasis Daytona API dengan caching toolbox proxy URL.
- **Delta File Sync**: Cuma mengirim file yang berubah/dihapus (berbasis hash) biar hemat bandwidth & super cepat!
- **Cloud Terminal & Fleet Control**: Jalankan `npm install`, `npm run build`, server dev, inspeksi database (`sandbox_db_inspect`), git di VM (`sandbox_git`), manajemen `.env` VM, & pantau CPU/RAM dengan grafik **Vico Compose M3**.
- **Playwright Screenshot & E2E QA**: `sandbox_capture_screenshot` & `sandbox_e2e_verify` mengambil bukti visual Light/Dark Mode & menguji alur interaktif web nyata.
- **Hosting & Public Tunnel**: Dukung mode dev / always-on, **Cloudflare Named Tunnel** untuk domain permanen, serta **auto-fallback SSH tunnel** (`localhost.run` / `pinggy`) kalau `api.trycloudflare.com` diblokir jaringan VM.

---

### 8. 🐙 GitHub Connector, Smart Push & Local JGit Snapshots
- **Explore, Pin & Clone**: Jelajah repositori & branch, *pin* file penting langsung ke konteks chat, dan **clone hingga 1.500 file** langsung ke Virtual Workspace (plus sync otomatis ke Daytona VM).
- **Smart Diff Push & AI Commit Message**: Bandingkan SHA-1 workspace terhadap branch GitHub, buat pesan **Conventional Commits** otomatis via Gemini, lalu push ke branch aktif atau bikin branch baru secara atomic.
- **Local Workspace Git (Eclipse JGit)**: Simpan *snapshot commit* lokal di HP tanpa internet, lihat riwayat commit, bandingkan **Myers line-by-line diff** (`java-diff-utils`), dan *restore* workspace ke titik mana pun kapan saja!

---

### 9. 🎨 Interactive Artifact Live Canvas & Visual Element Targeter
- **Render Multi-Format**: Preview langsung untuk blok kode `html`, `svg`, `mermaid`, `markdown`, dan snippet kode — lengkap dengan preset viewport (*Mobile*, *Tablet*, *Desktop*), toggle tema terang/gelap, dan zoom.
- **Visual Element Targeter**: Aktifkan mode inspeksi, **ketuk elemen UI apa pun** di WebView Canvas → tangkap `tagName`, CSS `selector`, cuplikan teks, & `outerHtml` → kirim jadi instruksi revisi super presisi ke AI!
- **Live Code Editor, Diff & Console**: Edit kode langsung, cek Myers diff, baca `console.error`/exception WebView, lalu lempar ke **Auto-Fix AI**.

---

### 10. 🧬 Context Memory Manager, Backup & Universal Chat Importer
- **3 Strategi Konteks**:
  - `Full History` — kirim seluruh riwayat chat.
  - `Smart Rolling` — ringkas pesan lama otomatis oleh AI sambil menjaga N pesan terbaru utuh & dedup blok kode lama.
  - `Sliding Window` — hanya kirim N pesan terakhir + opsi **Smart Recall** untuk hemat token.
- **Override Per Sesi & Telemetri Token**: Atur strategi memori khusus tiap obrolan sambil memantau penggunaan token terhadap limit **1M konteks**.
- **Universal Importer & Full Backup (`v3`)**: Impor chat dari ekspor ChatGPT / Claude / JSON / Markdown, ekspor percakapan ke `.md` / `.json`, atau buat backup penuh (**opsi dengan secret terproteksi Biometric atau tanpa secret**).

---

### 11. 🎙️ Multimodal Input, Voice Audio & Background Resilience
- **Multimodal Attachments & Share Target**: Lampirkan **Gambar** (auto-kompres `image/webp` maks `1600px`), **PDF**, **Audio**, **Video** (diputar dengan **Media3 ExoPlayer**), dan **File Teks/Kode**. Bisa juga langsung **Share ke Adam Studio** dari aplikasi lain (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`).
- **Dual STT & TTS**: Rekam WAV native untuk transkripsi lewat **Gemini AI Audio**, fallback **Android SpeechRecognizer**, plus pembacaan respons lewat **Android Text-to-Speech** dengan `TranscriptNormalizer`.
- **Rich Markdown + LaTeX + Zoomable Image**: Tabel rapi, syntax highlighting, preview gambar bisa di-cubit zoom (`zoomable`), & rumus matematika native via **jlatexmath-android**.
- **Tetap Jalan di Background**: `AgentForegroundService` (`dataSync`) menjaga streaming AI tetap hidup saat kamu pindah aplikasi (lengkap dengan tombol **Hentikan** di notifikasi), plus `WorkspaceSyncWorker` (periodik 6 jam) & pemulihan otomatis kalau proses Android sempat dimatikan.

---

### 12. 🎭 Tema Studio, Kerapatan UI & Adaptive Layout
- **4 Theme Skins**:
  - 🌑 **Obsidian** *(default)* — hitam karbon studio, fokus kode maksimal.
  - 🌇 **Claude Dusk** — abu hangat nyaman untuk baca panjang.
  - 🌌 **Cyber Aurora** — biru malam elektrik dengan aksen neon sian.
  - 📄 **Paper Editorial** — tema terang kontras tajam ala editorial.
- **Interface Density**: Pilih **`Comfortable`** *(lega)* atau **`Compact`** *(padat muat banyak info)* — otomatis mengubah header, bubble chat, kartu plan/tool, composer, & sidebar lewat `LocalStudioDensity`.
- **Adaptive Screen Support**: Nyaman dipakai di HP portrait, foldable, maupun tablet (`material3.adaptive`).

---

## 🔄 Alur Kerja (Workflow) End-to-End

### A. Workflow Harian dengan MCP Connectors (Gmail / Sheets / Docs / Canva)
```text
1. Buka Hub → Connectors (MCP) → pilih preset (Composio / Zapier / Custom MCP)
2. Tempel API Key / Token (atau pilih "Tanpa Auth" untuk MCP dokumentasi publik)
3. Klik "Tes Koneksi & Deteksi Tools" → centang tool yang ingin diaktifkan → Simpan
4. Kembali ke Chat & tinggal suruh AI:
   - "Rangkum email yang belum kubaca hari ini di Gmail" (tool READ → jalan langsung!)
   - "Kirim balasan email ini ke tim" (tool ACTION → popup konfirmasi muncul!)
   - Pilih [Izinkan Sekali] / [Tolak] / [Selalu Izinkan]
5. Kapan saja ingin cabut izin otomatis → buka Connectors → ketuk chip [AUTO]
```

### B. Workflow Bikin Aplikasi Web (Mode Emergent)
```text
Prompt User
   │
   ├─► Klarifikasi 1× (jika domain belum jelas / belum pilih Raster AI vs Vektor SVG)
   ├─► Rencana Arsitektur & Kontrak Desain (emergent_plan)
   ├─► Scaffold Proyek (template .tpl modular / clone repo GitHub)
   ├─► Tulis & Patch Multi-File (+ generate aset visual / sub-agent parallel)
   ├─► Verifikasi Build (tsc / vite build / self-review)
   ├─► Visual QA Light & Dark Mode (Playwright screenshot / E2E di Daytona VM)
   └─► Live Preview / Export ZIP / Local JGit Snapshot / GitHub Smart Push 🚀
```

### C. Workflow Bikin Video / Klip (Mode Reanimate)
```text
Prompt / Video Mentah (≤ 200 MB)
   │
   ├─► Pilih layoutMode 1× (standard simetris vs social safe-zone 9:16)
   ├─► Jalur A (Motion Graphics): Tulis src/remotion/* + TTS/BGM/SFX + captions
   ├─► Jalur B (Video Clipper): Upload VM → probe → whisper transcribe (+ AI proofread)
   │                            → cut_clip → detect_scenes/track_faces → isi DEFAULT_EDL
   ├─► Preview 60fps di @remotion/player + QA still frame
   └─► Render MP4 H.264 nyata & unduh langsung ke HP 🎬
```

### D. Workflow Rancang & Uji Agent Harness (Mode Harness Builder)
```text
Prompt Kebutuhan Agent Harness
   │
   ├─► Clarify-First 1× (pilih stack: ts / python / spec-only & profil otonomi)
   ├─► Plan & Kontrak Arsitektur (emergent_plan: folder, tool schema, guardrails)
   ├─► Scaffold Modular (.tpl siap-GitHub: contracts, guards, tools, transport, loop)
   ├─► Audit Statis (`harnessAudit` via workspace_verify_project checkType="static")
   ├─► Dry-Run 5 Skenario di Daytona VM (checkType="test" / npm run dry-run / unittest)
   └─► Sinkronisasi AGENT_HARNESS.md & README.md → Push GitHub / Export ZIP 🧩
```

---

## 🧠 Katalog Model, Persona & Slash Commands

### Preset Model Gemini (`ModelCatalog`)
| Model ID | Nama | Context | Thinking Levels | Peran Utama |
| :--- | :--- | :---: | :--- | :--- |
| `gemini-4-hydrogen` | **Gemini 4 Hydrogen** *(default)* | 1M | `Low` / `Medium` / `High` | Flagship reasoning, arsitektur web kompleks, agentic workflow & multimodal |
| `gemini-3.8-flash` | **Gemini 3.8 Flash** | 1M | `Off` / `Minimal` / `Low` / `Medium` / `High` | Latensi rendah, fallback default, eksplorasi repo, ringkas konteks & STT |
| `gemini-3.1-flash-lite-image` | **Nano Banana 2 Lite** *(default image)* | — | — | Generate & edit gambar raster AI |
| `gemini-3.8-flash-tts` | **Gemini 3.8 Flash TTS** *(default audio)* | — | — | Narasi voiceover Remotion & audio WAV |
| *Custom Model ID* | Bebas ketik! | Sesuai endpoint | Auto-detect | Diteruskan langsung ke endpoint Gemini SSE (prefix `models/` dirapikan otomatis) |

### 6 Persona Siap Pakai (`PersonaCatalog`)
1. **Emergent E1** *(default, `High`)* — *The Smartest Web Builder*, arsitek produk & UI/UX craftsman anti-template.
2. **Adam Studio Pro** *(`Medium`)* — asisten principal serba bisa untuk coding, arsitektur, & UI.
3. **Principal Engineer** *(`High`)* — fokus edge-case, concurrency, keamanan, & TypeScript strict.
4. **UI/UX Craftsman** *(`Medium`)* — fokus estetika flagship, tipografi, & animasi adaptif.
5. **Executive Brief** *(`Low`)* — super ringkas, padat, langsung poin aksi.
6. **Reanimate Director** *(`Medium`)* — sutradara motion graphics Remotion & video vertikal viral.

### Slash Commands Cepat di Composer
`/build` • `/ui` • `/reanimate` • `/tiktok` • `/diagram` • `/review` • `/architect` • `/refactor` • `/sql`

---

## 🛡️ Keamanan, Enkripsi & Izin Android

- **Hardware-Backed Secret Vault (`SecretVault`)**: Semua kredensial (`apiKey`, `githubToken`, `daytonaApiKey`, `cloudflareTunnelToken`, dan `apiKey` tiap konektor MCP) dienkripsi menggunakan **Google Tink (`AES256_GCM`)** dengan Master Key di **Android Keystore** (`android-keystore://adam_studio_master_key_v1`) berprefiks `tink:v1:`.
- **Biometric / Device Credential Gate**: Melihat/mengedit secret atau mengekspor backup yang berisi API key wajib melewati `BiometricPrompt` (sidik jari / wajah / PIN / pola perangkat).
- **Redaksi Secret di MCP**: Kunci API konektor disensor jadi `[REDACTED]` sebelum masuk ke pesan error, preview konfirmasi, maupun output tool.
- **Cleartext HTTP Terkunci**: `network_security_config.xml` memblokir `http://` biasa secara global dan hanya mengizinkannya untuk `localhost` / `127.0.0.1` (buat proxy lokal).
- **Atomic External Payload Offloading**: Chat atau workspace raksasa (`>= 180.000` karakter) otomatis dipindahkan dari Room SQLite ke file atomik `.json` + `.bak` dengan `fd.sync()` biar bebas crash batas `CursorWindow` Android!
- **Minimal Permissions (Play-Friendly!)**:
  - `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`.
  - **Tanpa** izin penyimpanan luas (`READ_EXTERNAL_STORAGE` / `READ_MEDIA_*`) — pilih file/gambar murni pakai **Android Photo Picker** & **Storage Access Framework (SAF)**.

---

## ⚙️ Peta In-App Settings (5 Tab)

| Tab | Yang Bisa Kamu Atur |
| :--- | :--- |
| **0. Koneksi** | Gemini API Key Pool (multi-key, Probe Keys, Reset Cooldown, Biometric reveal), Gemini Base URL override, GitHub PAT, Daytona API Key & URL, Cloudflare Named Tunnel Token & Hostname, Auto-Fallback SSH Tunnel |
| **1. Memori** | Strategi konteks (`Full History` / `Smart Rolling` / `Sliding Window`), jumlah pesan terbaru dipertahankan (4–40), batch ringkasan, Smart Recall, dedup blok kode lama, & Auto-Continue on Error |
| **2. Persona** | Pilih 6 preset persona, edit System Instruction global, Thinking Level, Max Output Tokens, Google Search Grounding, URL Context, Auto-Fallback model, Tiered Model Routing, Model Image/TTS, & Demo Mode |
| **3. Tema** | Pilih 4 Theme Skins (*Obsidian*, *Claude Dusk*, *Cyber Aurora*, *Paper Editorial*), Kerapatan UI (`Comfortable` vs `Compact`), Auto-Open Artifacts, Sound Chime, & mode STT (`Gemini AI Audio` vs `Android Speech`) |
| **4. Data** | Ekspor Backup Lengkap `.json` (opsi sertakan secret terproteksi biometric / tanpa secret), Impor/Restore Backup, Universal Chat Importer, & Hapus Semua Percakapan |

> 🔌 **Catatan:** Pengaturan **MCP Connectors** berada di menu **Hub → Connectors (MCP)** agar rapi, terpisah dari pengaturan inti, dan gampang diakses kapan saja saat chat!

---

## 🏗️ Arsitektur Sistem & Modular Layering

Aplikasi dibangun dengan **MVVM + Clean Modular Domain** dan lightweight manual DI (`AppContainer`) — terpisah tegas per tanggung jawab (sesuai `AGENTS.md`):

```text
+----------------------------------------------------------------------------------+
|                       JETPACK COMPOSE UI LAYER (M3)                              |
|  MainActivity (tipis: lifecycle, SAF, edge-to-edge) -> StudioRootScreen          |
|  Components: Header, Sidebar, ChatList, Composer, Markdown/LaTeX, SoraEditor     |
|  Sheets: ArtifactPanelSheet | WorkspacePanelSheet (Files/Preview/Terminal/VM)    |
|          AgentRunInspectorSheet                                                  |
|  Dialogs: SettingsDialog (5 Tab) | ConnectorsDialog & McpApprovalDialog          |
|           GitHubDialogs | ContextManager | ModelSelector | RemotionRender        |
+----------------------------------------+-----------------------------------------+
                                         | StateFlow & UI Events
                                         v
+----------------------------------------------------------------------------------+
|                   DI (AppContainer) & VIEWMODEL COORDINATORS                     |
|  StudioViewModel (thin facade)                                                   |
|  Coordinators: ChatStream | StreamingRun | WorkspaceArtifact | DaytonaWorkspace  |
|                DaytonaFleet | DaytonaHosting | GitAndContext | MediaAttachment   |
|                McpConnector                                                      |
|  Background: AgentForegroundService (dataSync) | WorkspaceSyncWorker (6h)        |
+-------------------+--------------------------------------------+-----------------+
                    |                                            |
                    v                                            v
+----------------------------------------+   +-------------------------------------+
|        AGENT HARNESS & DOMAIN          |   |             DATA LAYER              |
|  - HarnessOrchestrator & ToolRegistry  |   |  Local:                             |
|  - ParallelSegmentScheduler            |   |   - StudioDatabase (Room + Offload) |
|  - SubAgentOrchestrator (5 roles)      |   |   - SettingsStore (DataStore)       |
|  - Guards: DoomLoop, VerifyGate, Cache |   |   - McpConnectorStore (DataStore)   |
|  - McpSchemaAdapter & DynamicBridge    |   |   - SecretVault (Tink AES-256-GCM)  |
|  - WorkspaceEngine, Scaffolder (.tpl)  |   |  Remote (OkHttp Cancellable):       |
|  - HarnessSpecAuditGuard & Templates   |   |   - GeminiEngine + KeyPoolCooldown  |
|  - WorkspaceGitEngine (JGit + Diff)    |   |   - McpStreamableHttpClient         |
|  - ReanimateTemplate & SelfReview      |   |   - GitHubClient & DaytonaClient    |
|  - ContextAndImporter & ArtifactEngine |   |                                     |
+----------------------------------------+   +-------------------------------------+
```

---

## 📂 Struktur Direktori Proyek

```text
.
├── .github/workflows/build-android-apk.yml    # CI/CD otomatis unit test + Release APK
├── AGENTS.md                                  # Aturan arsitektur, modularitas & verifikasi repo
├── REANIMATE_AGENT_HARNESS.md                 # Spesifikasi portabel lengkap Mode Reanimate
├── gradle/libs.versions.toml                  # Version catalog seluruh dependensi
└── app/
    ├── build.gradle.kts                       # Config build, signing, R8 & Robolectric
    ├── proguard-rules.pro                     # Aturan minify & shrink resource
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml            # Permissions, Share Intents, Foreground Service
        │   ├── assets/textmate/               # Grammar & theme TextMate untuk Sora Editor
        │   ├── resources/templates/           # Template proyek statis (.tpl) & starter harness/
        │   ├── res/                           # Adaptive icons, drawables, fonts, network config
        │   └── java/com/adamstudio/workspace/
        │       ├── MainActivity.kt            # Entry point tipis (edge-to-edge + SAF + mount UI)
        │       ├── di/AppContainer.kt         # Lightweight manual DI container
        │       ├── audio/                     # WAV recorder, Android STT, TTS & normalizer
        │       ├── data/
        │       │   ├── local/                 # RoomDatabase, SettingsStore, McpConnectorStore, SecretVault
        │       │   ├── model/                 # ChatModels, McpConnectorModels, ModelCatalog, PersonaCatalog
        │       │   └── remote/                # GeminiEngine, McpStreamableHttpClient, GitHubClient, Daytona*
        │       ├── domain/                    # Workspace*, HarnessSpecAuditGuard, HarnessStarterTemplates, Git, Remotion, SelfReview, Image
        │       ├── harness/
        │       │   ├── automation/            # PlanReconciler, PreTurnVmBootstrapper, VmWriteThrough
        │       │   ├── core/                  # HarnessContracts, Orchestrator, ParallelScheduler, ToolRegistry
        │       │   ├── guards/                # DoomLoop, VerifyGate, ContextCompactor, CacheInvalidator, Scratchpad
        │       │   ├── prompt/                # SystemPromptCatalog, SkillRouter, PreFlightCodeAnalyzer
        │       │   ├── singleturn/            # SingleTurnAiService & DemoStreamSimulator
        │       │   ├── subagent/              # SubAgentOrchestrator (5 specialist roles)
        │       │   ├── tools/                 # CodeIntel, Workspace, GitHub, Daytona, VideoClipper, MCP Bridge/Adapter
        │       │   ├── transport/             # GeminiFilesClient, GeminiPayloadBuilder, GeminiSseClient
        │       │   └── web/                   # WebResearchService
        │       ├── service/                   # AgentForegroundService & WorkspaceSyncWorker
        │       └── ui/
        │           ├── screen/                # StudioRootScreen
        │           ├── theme/                 # 4 ThemeSkins, StudioDensityMetrics, Typography
        │           ├── viewmodel/             # StudioViewModel + coordinators/ (8 coordinator + host/session helpers)
        │           ├── components/            # Header, Sidebar, Composer, Markdown, Sora, Cards, Popovers
        │           ├── dialogs/               # Settings, Connectors, McpApproval, GitHub, Context, Model, Remotion
        │           └── sheets/                # ArtifactPanel, AgentRunInspector & WorkspacePanel (Files/Preview/Terminal/VM)
        └── test/java/com/adamstudio/workspace/ # 67 file JVM unit & Robolectric tests (543 tests!)
```

---

## 🧰 Tech Stack & Dependensi

Semua versi terkelola di [`gradle/libs.versions.toml`](gradle/libs.versions.toml):

| Kategori | Teknologi / Library | Versi |
| :--- | :--- | :--- |
| **Bahasa & Toolchain** | Kotlin / JVM / KSP | `2.3.20` / Java `17` / KSP `2.3.15` |
| **Android Build** | AGP / `minSdk` / `compileSdk` & `targetSdk` | `9.0.1` / `26` / `36` |
| **UI & Layout** | Jetpack Compose BOM, Material 3, Icons Extended, Adaptive M3 | `2026.03.01` / Adaptive `1.1.0` |
| **State & Background** | Lifecycle ViewModel, Coroutines, WorkManager | `2.10.0` / `1.10.2` / `2.10.1` |
| **Storage & JSON** | Room (`runtime`, `ktx`, `ksp`), DataStore Preferences, Kotlinx Serialization | `2.8.5` / `1.3.0` / `1.8.1` |
| **Networking** | OkHttp (SSE streaming & cancellable calls) | `4.12.0` |
| **Keamanan** | Google Tink Android (`AES256_GCM`), AndroidX Biometric | `1.15.0` / `1.4.0` |
| **Code Editor & Git** | Rosemoe Sora Editor + TextMate, Eclipse JGit, Java Diff Utils | `0.23.6` / `6.9.0` / `4.12` |
| **Media & Visual** | Coil 3 (`compose`, `svg`), Media3 ExoPlayer, WebKit, Vico M3, Zoomable, JLaTeXMath | `3.1.0` / `1.11.1` / `1.18.0` / `2.0.1` / `2.11.1` / `0.2.0` |
| **Testing** | JUnit 4, Robolectric (SDK 35), Compose UI Test JUnit4, Coroutines Test | `4.13.2` / `4.16.1` / `1.10.2` |

---

## 🛠️ Build Lokal, Signing & CI/CD GitHub Actions

### Build di Komputer Lokal
1. Siapkan **JDK 17+** dan **Android SDK Platform 36** (`ANDROID_SDK_ROOT` / `ANDROID_HOME`).
2. Jalankan:
   ```bash
   ./gradlew :app:assembleDebug
   ./gradlew :app:assembleRelease
   ```
3. File APK muncul di `app/build/outputs/apk/debug/` atau `app/build/outputs/apk/release/`.

### Pipeline Otomatis GitHub Actions
Workflow [`.github/workflows/build-android-apk.yml`](.github/workflows/build-android-apk.yml) otomatis jalan setiap ada push ke `main`/`master` (atau manual lewat `workflow_dispatch`):
1. Setup **JDK 21**, **Android SDK 36**, dan **Gradle 9.3.1**.
2. Cache & pre-warm SDK Robolectric 35 biar test ngebut.
3. Decode secret `RELEASE_KEYSTORE_BASE64` (atau fallback deterministik `debug.keystore.base64`).
4. Jalankan **seluruh unit & Robolectric tests** (`gradle testDebugUnitTest --no-daemon`).
5. Build signed & minified Release APK (`gradle assembleRelease --no-daemon`).
6. Terbitkan `adam-studio-android-release.apk` ke **GitHub Release `android-release-latest`**! 🚀

---

## 🧪 Testing & Verifikasi

Jalankan **seluruh suite** (67 suite, JVM Unit + Robolectric SDK 35 Compose UI tests — **tanpa perlu emulator!**):

```bash
./gradlew :app:testDebugUnitTest
```

Status terverifikasi terakhir:
- ✅ **`563 / 563` test lulus** (`0 failed`, `0 errors`, `0 skipped`)
- ✅ Build & kompilasi Kotlin/Compose hijau (`compile_applet` sukses)
- Termasuk cakupan untuk **Harness Builder** (`HarnessBuilderModeTest`, `HarnessBuilderHardeningTest`, `HarnessBuilderFinalE2eTest`, & `HarnessBuilderUiRobolectricTest` — termasuk eksekusi nyata Python `unittest` & `ThreadPoolExecutor`, Node 22 dry-run/resilience, audit statis, dan regresi non-interferensi lintas mode), **MCP Connectors** (`McpStreamableHttpAndAdapterTest` & `McpConnectorsStoreAndUiRobolectricTest`), **Emergent Harness**, **Reanimate & AI Video Clipper**, **Daytona Hosting & Relay**, **GitHub Smart Push**, **Security/Redaction**, **Sticky Key Failover**, dan **Session Isolation**.

---

<p align="center">
  Dibuat dengan ☕, rasa penasaran tinggi, dan misi bikin <strong>workspace AI personal paling praktis di saku sendiri</strong>. 🚀
</p>
