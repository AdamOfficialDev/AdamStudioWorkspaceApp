# Adam Studio Workspace

<p align="center">
  <strong>Native Android AI Engineering Studio, Multi-File IDE &amp; Autonomous App Builder</strong>
</p>

<p align="center">
  Kotlin &bull; Jetpack Compose &bull; Material Design 3 &bull; Direct Gemini SSE &bull; Daytona Cloud VM &bull; GitHub API &amp; JGit &bull; Tink AES-256-GCM
</p>

---

**Adam Studio Workspace** adalah aplikasi Android native berarsitektur **MVVM + Clean Modular Domain** untuk pengembangan perangkat lunak berbasis AI secara end-to-end langsung dari perangkat Android. Aplikasi ini menggabungkan **Direct Gemini SSE Streaming Engine** dengan rotasi multi-API key, **Emergent E1 Autonomous App Builder**, **Sora Multi-File Code Editor** dengan **Static HTML/CSS/JS Offline Preview**, **Daytona Cloud Sandbox VM Proxy** (live compiler &amp; hosting untuk React/Vite/Next.js/full-stack), **GitHub Repository Connector &amp; Smart Push**, serta **Interactive Artifact Studio Canvas** lengkap dengan *Visual Element Targeter*.

> **Zero `.env` Setup:** Seluruh kredensial API, endpoint override, preferensi model, memori konteks, dan konfigurasi tema dikelola langsung dari **in-app Settings UI** dan disimpan terenkripsi menggunakan **Google Tink AES-256-GCM (Android Keystore)** tanpa membutuhkan file `.env` atau konfigurasi build-time eksternal.

---

## Daftar Isi

1. [Fitur Utama &amp; Kapabilitas](#fitur-utama--kapabilitas)
2. [Arsitektur Sistem &amp; Alur Data](#arsitektur-sistem--alur-data)
3. [Keamanan &amp; Enkripsi Data](#keamanan--enkripsi-data)
4. [Konfigurasi In-App Settings](#konfigurasi-in-app-settings)
5. [Tech Stack &amp; Dependensi](#tech-stack--dependensi)
6. [Struktur Proyek](#struktur-proyek)
7. [Build, Signing &amp; CI/CD GitHub Actions](#build-signing--cicd-github-actions)
8. [Unit Testing &amp; Verifikasi](#unit-testing--verifikasi)

---

## Fitur Utama &amp; Kapabilitas

### 1. Direct Gemini SSE Engine &amp; Multi-Key Pool
- **Direct Server-Sent Events (SSE) Streaming**: Koneksi streaming langsung ke endpoint Gemini (`:streamGenerateContent?alt=sse`) dengan parser block SSE real-time, pelacakan *Time To First Token* (TTFT), durasi *thinking*, kecepatan token/detik (`tokens/sec`), dan kalkulasi biaya USD otomatis per model.
- **Multi-Key Pool Rotation &amp; Circuit Breaker**: Mendukung banyak API Key Gemini (dipisahkan baris baru, koma, atau titik koma) dengan rotasi *round-robin*, *per-model cooldown* otomatis pada HTTP `429` (`rate_limit`) atau `5xx` (`overload`), penandaan `invalid_key` untuk `401/403`, serta tombol **Probe Keys** (`:countTokens`) dan **Reset Cooldown** di Settings.
- **Custom Gemini Base URL / Endpoint Override**: Mendukung pengalihan host endpoint API (reverse proxy, API gateway HTTPS, atau `http://localhost` / `http://127.0.0.1`) melalui Settings **Koneksi &rarr; Gemini API Base URL**. Normalisasi URL otomatis menghapus trailing slash dan sufiks versi (`/v1`, `/v1beta`).
- **Auto-Fallback &amp; Auto-Continue**: Beralih otomatis ke model cadangan saat model utama mengalami *overload*, serta melanjutkan generasi otomatis apabila stream terputus sementara atau mencapai batas putaran agent.
- **Grounding &amp; Reasoning Control**: Dukungan **Google Search Grounding**, **URL Context Inspection**, serta pengaturan **Thinking Level** (`Off`, `Minimal`, `Low`, `Medium`, `High`) yang otomatis menyesuaikan kapabilitas masing-masing model (`ModelCatalog.resolveValidThinkingLevel`).
- **Demo Mode Offline**: Mode simulasi penuh tanpa API Key yang menjalankan streaming SSE simulasi, timeline Emergent 4-tahap, dan preview HTML interaktif untuk uji coba instan.

### 2. Emergent E1 Autonomous App Builder &amp; Virtual Workspace IDE
- **Siklus Otonom 4-Fase (`Clarify -> Plan -> Build -> Verify`)**:
  - **Discovery &amp; Suggestions**: Agent memanggil `emergent_ask_clarification` untuk menampilkan kartu pertanyaan interaktif (pilihan tunggal, pilihan ganda, input kustom, dan rekomendasi arsitektur) sebelum menulis kode besar.
  - **Live Plan Tracker**: Kartu `EmergentPlanCard` memantau status setiap task (`pending`, `in_progress`, `completed`, `failed`) dan status build (`planning`, `building`, `verifying`, `ready`, `error`).
  - **Code Intelligence &amp; Diff Tracing**: Tool agent mencakup `code_locate`, `code_outline`, `code_read_lines`, `workspace_init_project`, `workspace_list_files`, `workspace_search`, `workspace_read_file`, `workspace_read_files`, `workspace_file_outline`, `workspace_write_file`, `workspace_patch_file`, `workspace_delete_file`, dan `workspace_verify_project`.
- **Sora Code Editor + TextMate Grammars**: Editor kode native berbasis **Rosemoe Sora Editor** lengkap dengan pewarnaan sintaks TextMate (`adam_obsidian.json`) untuk Kotlin, TypeScript/TSX, Python, HTML, CSS, JSON, Markdown, dan Shell.
- **Cloud Live Preview &amp; Static Offline Preview (`WorkspacePreviewTab`)**: Menjalankan proyek React/Vite/Next.js/full-stack secara penuh melalui **Daytona Cloud VM**, dilengkapi fallback preview offline di Android `WebView` untuk proyek statis HTML/CSS/JS/SVG/gambar lokal tanpa server eksternal.
- **Ekspor &amp; Manajemen File**: Jelajah tree file, buat/rename/hapus file, lihat unified diff, ekspor proyek menjadi arsip `.zip`, dan jalankan **Auto-Fix AI** bila ada error build atau runtime.

### 3. Daytona Cloud VM Sandbox &amp; Fleet Control
- **Provisioning &amp; Reuse Sandbox Otomatis**: Terintegrasi dengan Daytona API (`/api/sandbox`, snapshot `daytona-large`, label `adamProjectId`) termasuk caching sandbox state &amp; *toolbox proxy URL*.
- **Delta File Sync**: Sinkronisasi selektif berbasis hash file agar hanya file yang berubah atau terhapus yang dikirim ke VM.
- **Interactive Cloud Terminal &amp; Quick Exec**: Menjalankan perintah shell ringan hingga berat (`npm install`, `npm run build`, `npx vite`, `./gradlew`) dengan klasifikasi streaming command, tracking working directory (`cwd`), dan log ANSI-clean.
- **Live Preview Port &amp; Token Auth**: Menjalankan dev server di VM, memilih port preview (`5173`, `3000`, dll.), dan menampilkan Live Preview URL lengkap dengan token otorisasi.
- **VM Fleet &amp; `.env` Manager**: Melihat daftar seluruh sandbox Daytona aktif, attach/start/delete sandbox, membaca/mengedit `.env` VM langsung dari UI, dan memantau telemetri resource VM menggunakan grafik **Vico Compose M3**.

### 4. GitHub Repository Connector, Smart Push &amp; Local JGit Snapshots
- **Repository Connector &amp; Cloner**: Autentikasi via GitHub Personal Access Token (PAT), menjelajah daftar repo &amp; branch, menyematkan (*pin*) file repo langsung ke konteks prompt, serta mengklon repo hingga 1.500 file langsung ke **Emergent Virtual Workspace** (dan otomatis sinkron ke Daytona VM jika dikonfigurasi).
- **Smart Diff Analysis &amp; AI Commit Message**: Membandingkan SHA-1 workspace lokal terhadap tree branch GitHub target, menghasilkan pesan commit *Conventional Commits* (mode singkat atau detail) menggunakan Gemini, lalu melakukan push ke branch yang ada atau membuat branch baru secara atomic.
- **Local Workspace Git (Eclipse JGit)**: Menyimpan *snapshot commit* lokal di penyimpanan privat aplikasi, meninjau riwayat commit, memeriksa unified line-by-line diff (`java-diff-utils`), dan mengembalikan (*restore*) workspace ke commit sebelumnya.

### 5. Interactive Artifact Studio Canvas &amp; Visual Targeter
- **Multi-Format Canvas Rendering**: Render interaktif untuk blok kode `html`, `svg`, `mermaid`, `markdown`, dan snippet kode dengan preset ukuran viewport (*Mobile*, *Tablet*, *Desktop*), toggle tema terang/gelap, dan zoom.
- **Visual Element Targeter**: Mode inspeksi berbasis JS bridge di WebView Canvas; ketuk elemen UI mana pun untuk menangkap `tagName`, CSS `selector`, cuplikan teks, dan `outerHtml` lalu mengirimkannya sebagai target revisi terfokus ke AI.
- **Editable Code, Line Diff &amp; Console Pane**: Edit langsung kode artifact, bandingkan perubahan lewat Myers line diff, pantau `console.error`/runtime exception WebView, dan kirim error ke **Auto-Fix AI**.

### 6. Context Memory Manager &amp; Universal Chat Importer
- **3 Strategi Pengelolaan Konteks**:
  - **Full History**: Mengirim seluruh riwayat percakapan.
  - **Smart Rolling**: Peringkasan inkremental otomatis oleh AI (`compactContextIncremental`) untuk pesan lama sambil menjaga N pesan terbaru tetap utuh dan bebas duplikasi kode.
  - **Sliding Window**: Membatasi riwayat ke N pesan terakhir dengan dukungan **Smart Recall** dan deduplikasi blok kode lama.
- **Per-Session Override &amp; Telemetry**: Popover konfigurasi memori per sesi dengan metrik penggunaan token terhadap limit konteks 1M.
- **Universal Importer &amp; Full Backup**: Impor sesi dari ekspor ChatGPT/Claude/JSON/Markdown, ekspor percakapan ke `.md`/`.json`, serta backup penuh (`StudioBackupPayload v3`) dengan opsi apakah secret API disertakan atau disanitasi.

### 7. Multimodal Input, Voice Audio &amp; Background Resilience
- **Multimodal Attachments &amp; Share Target**: Mendukung lampiran Gambar (kompresi adaptif ke `image/webp` maksimal `1600px`), PDF, Audio, Video (pemutaran dengan **Media3 ExoPlayer**), dan Teks/Kode, serta menerima Intent Android `ACTION_SEND` dan `ACTION_SEND_MULTIPLE` dari aplikasi lain.
- **Dual Speech-to-Text &amp; Text-to-Speech**: Perekaman WAV native untuk transkripsi via **Gemini AI Audio**, fallback ke Android `SpeechRecognizer`, serta pembacaan respons via Android **Text-to-Speech** dengan `TranscriptNormalizer`.
- **Rich Markdown &amp; LaTeX Math**: Parser Markdown modular dengan tabel, syntax-highlighted code blocks, *zoomable* image preview (`zoomable`), dan rendering formula matematika LaTeX native via **jlatexmath-android**.
- **Foreground Service &amp; WorkManager Recovery**: `AgentForegroundService` (`dataSync`) menjaga streaming aktif saat aplikasi di-*minimize* lengkap dengan tombol *Hentikan* di notifikasi, sementara `WorkspaceSyncWorker` (periodik 6 jam) + `recoverInterruptedStreams()` memulihkan stream yang terhenti akibat *process kill*.

### 8. Tema Adaptif &amp; Kerapatan Antarmuka (*Interface Density*)
- **4 Studio Theme Skins**:
  - `Obsidian` (default — hitam karbon studio dengan fokus kode maksimal)
  - `Claude Dusk` (abu hangat nyaman untuk sesi baca panjang)
  - `Cyber Aurora` (biru malam elektrik dengan aksen neon sian)
  - `Paper Editorial` (tema terang kontras tajam ala editorial)
- **Interface Density (`Comfortable` vs `Compact`)**: Diimplementasikan melalui `LocalStudioDensity` (`StudioDensityMetrics`) di seluruh komponen utama—mengatur tinggi header, padding horizontal/vertical, jarak antar pesan chat, padding bubble pesan, kartu welcome, composer dock, thinking/tool/plan cards, dan kepadatan baris riwayat sidebar secara real-time.
- **Window Size Class Adaptive**: Mendukung layout responsif untuk ponsel, foldable, dan tablet melalui `androidx.compose.material3.adaptive`.

---

## Arsitektur Sistem &amp; Alur Data

Aplikasi menerapkan arsitektur **MVVM** dengan pemisahan layer **UI (Compose)**, **State Management (`StudioViewModel`)**, **Domain Engines**, dan **Data Layer (Local + Remote)**:

```text
+-----------------------------------------------------------------------------------+
|                         JETPACK COMPOSE UI LAYER (M3)                             |
|  MainActivity -> StudioHeader / SidebarDrawer / ChatMessageList / ChatComposer    |
|  Sheets: ArtifactPanelSheet | WorkspacePanelSheet (Files, Preview, Terminal, VM)  |
|  Dialogs: SettingsDialog (5 Tabs) | GitHubDialogs | ContextManager | ModelSelector |
+-----------------------------------------+-----------------------------------------+
                                          | StateFlow & UI Events
                                          v
+-----------------------------------------------------------------------------------+
|                        VIEWMODEL & SERVICE LAYER                                  |
|  StudioViewModel (+ Streaming, Workspace, Daytona, GitAndContext, Media)          |
|  AgentForegroundService (dataSync)  |  WorkspaceSyncWorker (WorkManager 6h)       |
+-------------------+---------------------------------------------+-----------------+
                    |                                             |
                    v                                             v
+---------------------------------------+   +---------------------------------------+
|          DOMAIN ENGINES               |   |            DATA LAYER                 |
|  - WorkspaceEngine & TemplateScaffolder|  |  Local:                               |
|  - WebAssetGenerator & SelfReview     |   |   - StudioDatabase (Room + External   |
|  - WorkspaceGitEngine (JGit + Diff)   |   |     Payload Offloading >= 180KB)      |
|  - ContextAndImporterEngine           |   |   - SettingsStore (DataStore Prefs)   |
|  - ArtifactEngine & TokenAndFormat    |   |   - SecretVault (Tink AES-256-GCM)    |
+---------------------------------------+   |  Remote (OkHttp Cancellable):         |
                                            |   - GeminiEngine + KeyPoolCooldownMgr |
                                            |   - GitHubClient (REST Tree/Commit)   |
                                            |   - DaytonaClient (Sandbox + Toolbox) |
                                            +---------------------------------------+
```

---

## Keamanan &amp; Enkripsi Data

- **Hardware-Backed Secret Vault (`SecretVault`)**: Seluruh kredensial sensitif (`apiKey`, `githubToken`, `daytonaApiKey`) dienkripsi menggunakan **Google Tink (`AES256_GCM`)** dengan Master Key yang disimpan di **Android Keystore** (`android-keystore://adam_studio_master_key_v1`) dan prefiks `tink:v1:` sebelum ditulis ke DataStore. Migrasi otomatis dijalankan untuk secret plaintext lama (`migratePlaintextSecretsIfNeeded`).
- **Biometric / Device Credential Gate (`StudioBiometricGate`)**: Akses untuk menampilkan (*reveal*) Gemini API Key, GitHub PAT, Daytona API Key, maupun ekspor backup berisi secret dilindungi oleh `BiometricPrompt` (`BIOMETRIC_STRONG`, `BIOMETRIC_WEAK`, dan `DEVICE_CREDENTIAL` PIN/pola/sandi perangkat).
- **Zero-Permission Media Selection &amp; Scoped Storage**: Memilih lampiran gambar/dokumen memakai Android Photo Picker (`PickVisualMedia`) dan Storage Access Framework (`GetContent` / `OpenDocument`) tanpa meminta izin penyimpanan luas (`READ_EXTERNAL_STORAGE` / `READ_MEDIA_*`).
- **Network Security Config (`res/xml/network_security_config.xml`)**: Memblokir trafik cleartext HTTP secara global (`cleartextTrafficPermitted="false"`) dan hanya mengizinkan `http://` untuk `localhost` dan `127.0.0.1` guna kebutuhan proxy lokal/emulator.
- **External Payload Atomic Offloading**: Percakapan atau workspace berukuran besar (`>= 180.000` karakter) otomatis dipindahkan dari SQLite Room ke file atomik `.json` + `.bak` dengan penulisan `fd.sync()` agar terhindar dari batas `CursorWindow` SQLite Android.

---

## Konfigurasi In-App Settings

Semua konfigurasi dilakukan di dalam aplikasi melalui ikon **Settings** (5 tab terstruktur):

| Tab | Opsi Konfigurasi |
| :--- | :--- |
| **0. Koneksi** | - **Gemini API Key Pool**: Multi-key (1 baris / koma per key), kontrol **Probe Keys** &amp; **Reset Cooldown**, proteksi Biometric Reveal.<br>- **Gemini API Base URL (Opsional)**: Default `https://generativelanguage.googleapis.com`; mendukung endpoint proxy HTTPS atau `http://localhost`.<br>- **GitHub PAT**: Token GitHub (`ghp_...` / `github_pat_...`) untuk konektor repo &amp; Smart Push.<br>- **Daytona API Key &amp; URL**: Default `https://app.daytona.io/api` untuk Cloud Sandbox VM &amp; Live Preview. |
| **1. Memori** | - **Strategi Konteks**: `Full History`, `Smart Rolling`, atau `Sliding Window`.<br>- **Sliding/Recent Window**, **Compact Batch Size**, **Smart Recall**, **Deduplikasi Kode Lama**, dan **Auto-Continue on Error** (maksimal retry). |
| **2. Persona** | - Preset siap pakai: **Emergent E1** (default, *High Thinking*), **Adam Studio Pro**, **Principal Engineer**, **UI/UX Craftsman**, dan **Executive Brief**.<br>- Editor **System Instruction** global, **Thinking Level**, **Max Output Tokens**, **Google Search Grounding**, **URL Context**, **Auto-Fallback**, dan **Demo Mode**. |
| **3. Tema** | - Pemilih visual **4 Theme Skins** (*Obsidian*, *Claude Dusk*, *Cyber Aurora*, *Paper Editorial*).<br>- **Kerapatan Antarmuka**: `Comfortable` (default) vs `Compact` (menskalakan header, padding bubble, kartu workspace, dan sidebar).<br>- Toggle **Auto-Open Artifacts**, **Sound Chime**, dan mode **STT** (*Gemini AI Audio* vs *Android Speech*). |
| **4. Data** | - **Ekspor Backup Lengkap (`.json`)** dengan opsi menyertakan secret (dilindungi biometric) atau tanpa secret.<br>- **Impor / Restore Backup** dan **Impor Chat Universal**.<br>- **Hapus Semua Percakapan** dengan dialog konfirmasi ganda. |

---

## Tech Stack &amp; Dependensi

Seluruh versi library dikelola melalui Version Catalog (`gradle/libs.versions.toml`):

| Kategori | Teknologi / Library | Versi |
| :--- | :--- | :--- |
| **Bahasa &amp; Toolchain** | Kotlin / JVM Target / KSP | `2.3.20` / Java `17` / KSP `2.3.15` |
| **Android Build** | Android Gradle Plugin / `minSdk` / `compileSdk` &amp; `targetSdk` | `9.0.1` / `26` / `36` |
| **UI &amp; Design** | Jetpack Compose BOM, Material 3, Material Icons Extended, Adaptive M3 | `2026.03.01` / Adaptive `1.1.0` |
| **Arsitektur &amp; Async** | Lifecycle ViewModel Compose, Kotlinx Coroutines, WorkManager | `2.10.0` / `1.10.2` / `2.10.1` |
| **Persistensi Lokal** | Room (`runtime`, `ktx`, `ksp`), DataStore Preferences, Kotlinx Serialization | `2.8.5` / `1.3.0` / `1.8.1` |
| **Networking** | OkHttp (SSE streaming &amp; cancellable calls) | `4.12.0` |
| **Keamanan** | Google Tink Android (`AES256_GCM`), AndroidX Biometric | `1.15.0` / `1.4.0` |
| **Code Editor &amp; Git** | Rosemoe Sora Editor + TextMate Language, Eclipse JGit, Java Diff Utils | `0.23.6` / `6.9.0` / `4.12` |
| **Media &amp; Visual** | Coil 3 (`compose`, `svg`), Media3 ExoPlayer, WebKit, Vico M3, Zoomable, JLaTeXMath | `3.1.0` / `1.11.1` / `1.18.0` / `2.0.1` / `2.11.1` / `0.2.0` |
| **Testing** | JUnit 4, Kotlinx Coroutines Test | `4.13.2` / `1.10.2` |

### Daftar Model Preset Bawaan (`ModelCatalog`)
- `gemini-4-hydrogen` (**Gemini 4 Hydrogen** — default, *1M context*, Thinking: `Low` / `Medium` / `High`)
- `gemini-3.8-flash` (**Gemini 3.8 Flash** — latensi rendah, default fallback, Thinking: `Off`–`High`)
- `gemini-2.5-flash` (**Gemini 2.5 Flash** — Thinking: `Off`, `Low`, `Medium`, `High`)
- `gemini-2.5-pro` (**Gemini 2.5 Pro** — Thinking: `Low`, `Medium`, `High`)
- Mendukung input **Custom Model ID** yang diteruskan langsung ke endpoint Gemini SSE.

---

## Struktur Proyek

```text
.
├── .github/workflows/build-android-apk.yml       # CI/CD otomatis build & rilis Release APK
├── gradle/libs.versions.toml                     # Version catalog seluruh dependensi
├── app/
│   ├── build.gradle.kts                          # Konfigurasi build, signing & ProGuard/R8
│   ├── proguard-rules.pro                        # Aturan R8 minify & resource shrinking
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml               # Permission, Share Intent filters, Services
│       │   ├── assets/textmate/                  # Theme & grammar TextMate (Kotlin, TS, Python, HTML, dll.)
│       │   ├── res/                              # Drawables, adaptive launcher icons, fonts, XML configs
│       │   └── java/com/adamstudio/workspace/
│       │       ├── MainActivity.kt               # Entry point edge-to-edge, permission, intent & sheet host
│       │       ├── audio/
│       │       │   └── SpeechAndAudioManager.kt  # WAV recorder, Android STT, TTS & TranscriptNormalizer
│       │       ├── data/
│       │       │   ├── local/
│       │       │   │   ├── RoomDatabase.kt       # StudioDatabase, ConversationDao & external payload store
│       │       │   │   ├── SecretVault.kt        # Tink AES-256-GCM encrypted keystore wrapper
│       │       │   │   └── SettingsStore.kt      # DataStore preferences & secret migration
│       │       │   ├── model/
│       │       │   │   ├── ChatModels.kt         # AppSettings, Conversation, VirtualWorkspace, ThemeSkin, DensityMode
│       │       │   │   ├── ModelCatalog.kt       # Katalog model Gemini, batas thinking & kalkulator biaya
│       │       │   │   └── PersonaCatalog.kt     # Preset persona AI, slash prompts & starter cards
│       │       │   └── remote/
│       │       │       ├── CancellableHttp.kt    # Wrapper OkHttp Call untuk pembatalan socket instan
│       │       │       ├── GeminiEngine.kt       # Orkestrator multi-round agentic & streaming Gemini
│       │       │       ├── GeminiSseAndPayload.kt# SSE reader, payload builder, fallback & grounding parser
│       │       │       ├── GeminiSingleTurnAndDemo.kt # Enhance, commit msg, WAV STT, compaction & Demo Mode
│       │       │       ├── GeminiToolDeclarations.kt  # Skema deklarasi function calling Emergent/GitHub/Daytona
│       │       │       ├── GeminiPlanAndToolDispatch.kt # Dispatcher eksekusi tool & update plan
│       │       │       ├── GeminiCodeIntelTools.kt    # Engine code_locate, code_outline & read lines
│       │       │       ├── KeyPoolCooldownManager.kt  # Rotasi API key, cooldown per-model & endpoint probe
│       │       │       ├── GitHubClient.kt       # REST API GitHub (tree, clone zip, SHA-1 diff & push)
│       │       │       ├── DaytonaClient.kt      # Sandbox lifecycle, toolbox proxy & delta sync
│       │       │       ├── DaytonaModels.kt      # DTO sandbox, telemetry, fleet & shell exec
│       │       │       ├── DaytonaWorkspaceOps.kt# Operasi file & terminal di Daytona VM
│       │       │       └── DaytonaTelemetryAndCodeIntel.kt # Metrik VM CPU/RAM & remote code search
│       │       ├── domain/
│       │       │   ├── ArtifactEngine.kt         # Ekstraktor blok ```html/svg/mermaid/code dari Markdown
│       │       │   ├── ContextAndImporterEngine.kt # Smart Rolling, Sliding Window & universal chat importer
│       │       │   ├── TokenAndFormatUtils.kt    # Estimator token, URL normalizer, Myers diff & filter helpers
│       │       │   ├── WorkspaceEngine.kt        # Operasi CRUD VirtualWorkspace & sinkronisasi path
│       │       │   ├── WorkspaceTemplateScaffolder.kt # Generator template React/Vite/Tailwind runnable
│       │       │   ├── WebAssetGenerator.kt      # Generator aset SVG adaptif & visual fallback
│       │       │   ├── WorkspaceToolHelpers.kt   # Verifier proyek & helper pencarian workspace
│       │       │   └── WorkspaceGitEngine.kt     # Local JGit snapshot commit, history & unified diff
│       │       ├── service/
│       │       │   ├── AgentForegroundService.kt # Foreground service dataSync saat AI streaming
│       │       │   └── WorkspaceSyncWorker.kt    # Worker periodik pemulihan stream & cleanup file orphan
│       │       └── ui/
│       │           ├── theme/                    # Theme.kt (4 Skins + StudioDensityMetrics) & Type.kt
│       │           ├── viewmodel/                # StudioViewModel + modul fitur modular
│       │           ├── components/               # Header, Sidebar, ChatList, Composer, Markdown, SoraEditor, Cards
│       │           ├── dialogs/                  # Settings (5 tab), GitHub, ContextManager, ModelSelector, Media
│       │           └── sheets/                   # ArtifactPanelSheet & WorkspacePanelSheet (Files/Preview/Terminal/VM)
│       └── test/java/com/adamstudio/workspace/
│           ├── StopAndCloneRegressionTest.kt     # Uji regresi cancel socket, ZIP clone, Daytona & delta sync
│           └── SettingsAndEndpointTest.kt        # Uji normalisasi Gemini Base URL, legacy JSON & key probing
└── settings.gradle.kts
```

---

## Build, Signing &amp; CI/CD GitHub Actions

### Build Lokal via Gradle
1. Pastikan **JDK 17+** dan **Android SDK Platform 36** (`ANDROID_SDK_ROOT` / `ANDROID_HOME`) sudah terpasang.
2. Bangun Debug APK atau Release APK langsung tanpa konfigurasi `.env`:
   ```bash
   ./gradlew :app:assembleDebug
   ./gradlew :app:assembleRelease
   ```
   Output APK tersedia di `app/build/outputs/apk/debug/` dan `app/build/outputs/apk/release/`.

### Konfigurasi Signing
- **Debug Build**: Menggunakan `debug.keystore` bawaan proyek (`debugConfig`).
- **Release Build**:
  - Jika environment variable `RELEASE_KEYSTORE_PATH` atau file `release.keystore` tersedia, Gradle memakainya bersama `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, dan `RELEASE_KEY_PASSWORD`.
  - Jika belum disetel, Gradle otomatis menandatangani dengan `debug.keystore` deterministik proyek agar instalasi pembaruan APK tidak gagal karena perbedaan sertifikat.

### GitHub Actions Release Pipeline
Workflow `.github/workflows/build-android-apk.yml` otomatis membangun **minified &amp; shrunk Release APK** pada setiap push ke branch `main`/`master` atau pemicu manual (`workflow_dispatch`):
1. Menyiapkan **JDK 21**, **Android SDK 36**, dan **Gradle 9.3.1**.
2. Mendekode secret `RELEASE_KEYSTORE_BASE64` (atau fallback deterministik `debug.keystore.base64`).
3. Menjalankan `gradle assembleRelease --no-daemon`.
4. Mengunggah `adam-studio-android-release.apk` ke **Workflow Artifacts** dan merilisnya ke tag **GitHub Release `android-release-latest`**.

---

## Unit Testing &amp; Verifikasi

Proyek dilengkapi suite **JVM Unit Tests** yang berjalan cepat tanpa memerlukan emulator atau perangkat fisik:

```bash
./gradlew :app:testDebugUnitTest
```

Cakupan test meliputi:
- **`StopAndCloneRegressionTest`**: Pembatalan socket OkHttp secara instan (`executeCancellable`), propagasi `CancellationException`, ekstraksi repositori ZIP di atas 45 file (`GitHubClient`), preservasi config `.mts`/`.mjs` pada scaffolder, reuse sandbox `daytona-large`, delta sync hash planning, cache toolbox TTL, serta klasifikasi perintah shell Daytona.
- **`SettingsAndEndpointTest`**: Normalisasi `geminiBaseUrl` (default, trailing slash, sufiks `/v1`/`/v1beta`, skema `https://` vs `http://127.0.0.1`), kompatibilitas deserialisasi JSON `AppSettings` versi lama yang belum menyimpan `geminiBaseUrl`, serta verifikasi bahwa `KeyPoolCooldownManager.getStatusSnapshot(..., probe = true)` benar-benar mengarahkan request probe ke custom base URL.
