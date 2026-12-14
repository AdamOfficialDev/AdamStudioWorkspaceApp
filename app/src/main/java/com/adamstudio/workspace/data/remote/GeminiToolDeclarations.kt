package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.domain.WorkspaceEngine
import org.json.JSONObject

internal fun summarizeToolArgs(name: String, a: JSONObject): String = when {
    name == "sandbox_capture_screenshot" -> {
        val phase = a.optString("phase", "check").ifBlank { "check" }
        val vps = a.optJSONArray("viewports")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.joinToString("+")
        }.orEmpty().ifBlank { "desktop+mobile" }
        "$phase ($vps)"
    }
    name == "sandbox_check_project" -> {
        val ct = a.optString("checkType", "all").ifBlank { "all" }
        val sub = a.optString("subdir").trim()
        if (sub.isNotBlank()) "$ct ($sub)" else ct
    }
    name == "sandbox_read_logs" -> "${a.optString("source", "all")} (${a.optInt("lines", 120)} baris)"
    name == "sandbox_e2e_verify" -> a.optString("route", "/").ifBlank { "/" }
    name == "sandbox_env" -> {
        val act = a.optString("action", "list").ifBlank { "list" }
        val tgt = a.optString("targetFile", ".env").ifBlank { ".env" }
        "$act ($tgt)"
    }
    name == "sandbox_process_control" -> {
        val act = a.optString("action", "status").ifBlank { "status" }
        val port = if (a.has("port")) " :${a.optInt("port")}" else ""
        "$act$port"
    }
    name == "sandbox_install_packages" -> {
        val mgr = a.optString("manager", "npm").ifBlank { "npm" }
        val cnt = a.optJSONArray("packages")?.length() ?: 0
        "$mgr ($cnt pkg)"
    }
    name == "sandbox_git" -> {
        val act = a.optString("action", "status").ifBlank { "status" }
        val br = a.optString("branch").trim()
        if (br.isNotBlank()) "$act ($br)" else act
    }
    name == "sandbox_db_inspect" -> {
        val act = a.optString("action", "tables").ifBlank { "tables" }
        val db = a.optString("dbPath").trim()
        if (db.isNotBlank()) "$act ($db)" else act
    }
    name == "sandbox_sync_vm" -> {
        val dir = a.optString("direction", "pull").ifBlank { "pull" }
        val cnt = a.optJSONArray("paths")?.length() ?: 0
        if (cnt > 0) "$dir ($cnt path)" else dir
    }
    name == "web_search_docs" -> "\"${a.optString("query").take(45)}\""
    name == "web_fetch_url" -> a.optString("url").take(50).ifBlank { name }
    name.startsWith("sandbox_") -> a.optString("command").ifBlank {
        if (name == "sandbox_start_preview") {
            val mode = a.optString("mode", "dev").ifBlank { "dev" }
            val port = a.optInt("port", 5173)
            if (mode == "production") "prod :$port" else "port $port"
        } else {
            name
        }
    }
    name == "workspace_init_project" -> a.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
    name == "code_locate" || name == "workspace_search" -> {
        val q = a.optString("query").ifBlank { a.optString("pattern") }
        "\"${q.take(45)}\""
    }
    name == "code_outline" || name == "workspace_file_outline" ->
        WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
    name == "code_read_symbol" -> {
        val p = WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
        val sym = a.optString("symbolName").trim()
        if (sym.isNotBlank()) "$p#$sym" else p
    }
    name == "code_trace_feature" -> {
        val q = a.optString("query").trim()
        val entry = WorkspaceEngine.normalizeWorkspacePath(a.optString("entryPath"))
        when {
            q.isNotBlank() && entry.isNotBlank() -> "\"${q.take(30)}\" @ $entry"
            q.isNotBlank() -> "\"${q.take(40)}\""
            entry.isNotBlank() -> entry
            else -> name
        }
    }
    name == "code_read_lines" || name == "workspace_read_file" || name == "github_read_file" -> {
        val p = WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
        if (a.has("startLine") || a.has("endLine")) {
            val s = if (a.has("startLine")) a.optInt("startLine") else 1
            val e = if (a.has("endLine")) a.optInt("endLine").toString() else "end"
            "$p:$s-$e"
        } else {
            p
        }
    }
    name == "workspace_write_files" -> {
        val count = a.optJSONArray("files")?.length() ?: 0
        "$count file (batch)"
    }
    name == "workspace_patch_files" -> {
        val count = a.optJSONArray("files")?.length() ?: 0
        "$count file (batch patch)"
    }
    name == "workspace_write_file" || name == "workspace_patch_file" || name == "workspace_delete_file" ->
        WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
    name == "emergent_update_task" -> "${a.optString("taskId")}:${a.optString("status")}"
    name == "workspace_checkpoint" -> "cp: ${a.optString("label", "safe-checkpoint").ifBlank { "safe-checkpoint" }.take(35)}"
    name == "workspace_diff" -> {
        val tgt = a.optString("against", "baseline").ifBlank { "baseline" }
        val p = WorkspaceEngine.normalizeWorkspacePath(a.optString("path"))
        if (p.isNotBlank()) "vs $tgt ($p)" else "vs $tgt"
    }
    name == "workspace_rollback" ->
        a.optString("checkpointId").ifBlank { a.optString("target", "last_checkpoint") }.ifBlank { "last_checkpoint" }
    name == "project_memory_read" -> "ADAM.md / memory.json"
    name == "project_memory_update" -> a.optString("category", "conventions").ifBlank { "conventions" }
    name == "workspace_self_review" -> "kontrak & dep audit"
    name == "generate_web_asset" -> {
        val kind = a.optString("kind", "illustration").ifBlank { "illustration" }
        val target = WorkspaceEngine.normalizeWorkspacePath(a.optString("targetPath")).ifBlank { "public/assets/$kind.svg" }
        "$kind: $target"
    }
    name == "delegate_subagent" -> "${a.optString("role", "code_explorer")}: ${a.optString("goal").take(32)}"
    else -> a.optString("path").ifBlank { a.optString("title") }.ifBlank { name }
}

internal fun buildCodeIntelDeclarations(): List<JSONObject> = listOf(
    toolDecl(
        "code_trace_feature",
        "Graf pelacakan fitur lintas-file dalam 1 panggilan: memetakan entry file, import/dependent, pemanggil simbol (caller line numbers), tautan API endpoint frontend-backend, serta otomatis membundle isi kode relevan & slice simbol file besar.",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fitur, domain, rute API, atau simbol yang ingin dilacak lintas file (mis. 'checkout', 'pricing', 'handleOrderSubmit')."},"entryPath":{"type":"STRING","description":"Opsional: path file awal jika sudah diketahui untuk ditelusuri graf dependency-nya."},"depth":{"type":"INTEGER","description":"Kedalaman graf import/dependent 1-3 (default 2)."},"includeCode":{"type":"BOOLEAN","description":"Default true: sertakan isi file terkait & slice simbol file besar langsung di respons."}},"required":["query"]}""",
    ),
    toolDecl(
        "code_locate",
        "Cari lokasi simbol (nama class/fungsi/hook dengan Lstart-Lend), baris kode (+ enclosing symbol & snippet), atau nama file secara cepat di repo GitHub, VM Daytona, workspace, dan lampiran besar.",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fungsi/class/variabel, potongan kode, regex, atau fragmen path file."},"dir":{"type":"STRING","description":"Opsional: filter subfolder seperti src/components"},"kind":{"type":"STRING","enum":["all","symbol","text","file"],"description":"Default 'all'. Gunakan 'symbol' untuk lompat langsung ke definisi fungsi/class."},"isRegex":{"type":"BOOLEAN"},"includeSnippet":{"type":"BOOLEAN"}},"required":["query"]}""",
    ),
    toolDecl(
        "code_outline",
        "Ekstrak peta simbol (class, interface, fun/function, @Composable, hook, heading) beserta rentang baris Lstart-Lend dari file besar.",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"query":{"type":"STRING","description":"Opsional: filter nama simbol"}},"required":["path"]}""",
    ),
    toolDecl(
        "code_read_symbol",
        "Baca satu fungsi/komponen/class/simbol secara utuh berdasarkan namanya dari file (termasuk file 5.000+ baris) tanpa paginasi manual—otomatis menyertakan header imports & rentang Lstart-Lend penuh.",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"symbolName":{"type":"STRING","description":"Nama fungsi, komponen, hook, atau class yang ingin dibaca penuh."},"contextLines":{"type":"INTEGER","description":"Baris konteks sebelum/sesudah simbol (default 6)."}},"required":["path","symbolName"]}""",
    ),
    toolDecl(
        "code_read_lines",
        "Baca isi file bernomor baris (hingga 1.500 baris utuh sekaligus untuk file standar, atau rentang startLine/endLine spesifik untuk file raksasa multi-ribu baris).",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}""",
    ),
)

internal fun buildWorkspaceDeclarations(daytonaActive: Boolean = true): List<JSONObject> {
    val initTemplateEnum = if (daytonaActive) {
        """["vite-react-ts","vite-vanilla-ts","nextjs-app","fullstack-vite-express","fullstack-vite-sqlite","node-express-api","python-fastapi","static-html"]"""
    } else {
        """["vite-react-ts","vite-vanilla-ts","static-html"]"""
    }
    val initDesc = if (daytonaActive) {
        "Scaffold proyek baru sekaligus dalam 1 langkah via CLI resmi di Daytona (npm/pip) atau template instan. Mendukung SPA (`vite-react-ts`, `vite-vanilla-ts`, `static-html`), SSR (`nextjs-app`), fullstack (`fullstack-vite-express`, `fullstack-vite-sqlite` dengan DB SQLite persisten + Vitest), dan backend API (`node-express-api`, `python-fastapi`). Gunakan ini daripada menulis package.json/vite.config/tsconfig/requirements.txt satu per satu."
    } else {
        "Scaffold proyek client-side baru sekaligus dalam 1 langkah (template instan WebView lokal: `vite-react-ts`, `vite-vanilla-ts`, `static-html`; template fullstack/Next.js/backend butuh DAYTONA_API_KEY). Gunakan ini daripada menulis package.json/vite.config/tsconfig satu per satu."
    }
    return listOf(
        toolDecl("emergent_ask_clarification", "Tampilkan kartu pertanyaan interaktif + rekomendasi AI.", """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"subtitle":{"type":"STRING"},"recommendation":{"type":"STRING"},"questions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"question":{"type":"STRING"},"type":{"type":"STRING"},"placeholder":{"type":"STRING"},"allowCustomInput":{"type":"BOOLEAN"},"options":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"label":{"type":"STRING"},"description":{"type":"STRING"},"recommended":{"type":"BOOLEAN"}},"required":["id","label"]}}},"required":["id","question","type"]}}},"required":["title","questions"]}"""),
        toolDecl(
            "emergent_set_plan",
            "Tetapkan Blueprint Plan, kontrak arsitektur (filesContract, architectureNotes, designContract, apiContract), dan daftar task di Emergent Plan Card (gunakan mode='merge' saat menambah task lanjutan tanpa mereset tahap yang sudah selesai).",
            """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"summary":{"type":"STRING"},"mode":{"type":"STRING","enum":["merge","replace"]},"stack":{"type":"ARRAY","items":{"type":"STRING"}},"filesContract":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar path file target yang akan dibuat/diubah agar konsisten antar putaran."},"architectureNotes":{"type":"STRING","description":"Kontrak tipe data bersama, struktur state/rute, & struktur modul."},"designContract":{"type":"STRING","description":"Kontrak visual permanen: palet warna hex/token, font pairing, tema terang/gelap, gaya kartu & layout agar konsisten di seluruh putaran."},"apiContract":{"type":"STRING","description":"Kontrak endpoint REST/API, skema request/response JSON, & model data backend-frontend."},"status":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"tasks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"title":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"detail":{"type":"STRING"}},"required":["id","title","status"]}}},"required":["title","summary","tasks"]}""",
        ),
        toolDecl("emergent_update_task", "Update status satu task di Emergent Plan Card.", """{"type":"OBJECT","properties":{"taskId":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"planStatus":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"detail":{"type":"STRING"}},"required":["taskId","status"]}"""),
        toolDecl("workspace_init_project", initDesc, """{"type":"OBJECT","properties":{"template":{"type":"STRING","enum":$initTemplateEnum,"description":"Pilih template sesuai arsitektur proyek."},"projectTitle":{"type":"STRING","description":"Judul proyek untuk <title>, SEO, dan metadata."},"extraDependencies":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar paket tambahan npm/pip yang dipasang otomatis saat scaffold (mis. ['recharts','zustand'] atau ['pydantic','sqlalchemy'])."},"installDeps":{"type":"BOOLEAN","description":"Default true: jalankan npm/pip install di Daytona VM saat init."},"overwrite":{"type":"BOOLEAN","description":"Default false: hanya isi file yang belum ada. Set true untuk reset bersih file proyek saat ganti stack/template (mempertahankan ADAM.md/.adam)."}},"required":["template"]}"""),
        toolDecl("workspace_list_files", "Daftar file di Emergent Virtual Workspace & VM tree.", """{"type":"OBJECT","properties":{"dir":{"type":"STRING"},"query":{"type":"STRING"}}}"""),
        toolDecl("workspace_read_files", "Membaca hingga 16 file sekaligus dalam 1 batch paralel dari workspace atau VM (mendukung rentang startLine/endLine per file).", """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}}},"required":["files"]}"""),
        toolDecl("workspace_write_file", "Menulis atau membuat satu file fitur/komponen lengkap tanpa placeholder.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING"}},"required":["path","content"]}"""),
        toolDecl(
            "workspace_write_files",
            "Menulis atau memperbarui hingga 16 file sekaligus secara paralel dalam 1 putaran untuk mempercepat pembangunan fitur multi-modul.",
            """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING"}},"required":["path","content"]}}},"required":["files"]}""",
        ),
        toolDecl(
            "workspace_patch_file",
            "Mengedit satu atau beberapa blok (hunk) pada file yang sudah ada tanpa menulis ulang seluruh file (otomatis fallback membaca dari Daytona VM bila belum disinkron ke IDE).",
            """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"},"patches":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["replace"]}}},"required":["path"]}""",
        ),
        toolDecl(
            "workspace_patch_files",
            "Terapkan patch bedah terkoordinasi ke banyak file sekaligus (hingga 16 file atomik dalam 1 putaran — mendukung fallback baca file dari Daytona VM).",
            """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"},"patches":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["replace"]}}},"required":["path"]}}},"required":["files"]}""",
        ),
        toolDecl("workspace_delete_file", "Menghapus file dari workspace dan menyinkronkannya ke Daytona VM.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"}},"required":["path"]}"""),
        toolDecl("workspace_verify_project", "Memvalidasi import/export, kelengkapan kode, keamanan secret, anti-monolith, dan menjalankan typecheck/eslint/build/compileall lintas Node & Python di Daytona VM.", """{"type":"OBJECT","properties":{}}"""),
        toolDecl(
            "workspace_checkpoint",
            "Simpan snapshot checkpoint in-memory sebelum melakukan refactor besar atau perubahan berisiko agar bisa dibandingkan (diff) atau di-rollback jika rusak.",
            """{"type":"OBJECT","properties":{"label":{"type":"STRING","description":"Nama singkat checkpoint, mis. 'before-auth-refactor'."}},"required":["label"]}""",
        ),
        toolDecl(
            "workspace_diff",
            "Tampilkan unified diff (+added/-removed lines) workspace saat ini dibandingkan baseline awal sesi atau checkpoint tertentu.",
            """{"type":"OBJECT","properties":{"against":{"type":"STRING","description":"Target pembanding: 'baseline', 'last_checkpoint', atau ID/label checkpoint (default 'baseline')."},"path":{"type":"STRING","description":"Opsional: filter path file atau subfolder tertentu."}},"required":[]}""",
        ),
        toolDecl(
            "workspace_rollback",
            "Kembalikan seluruh workspace atau daftar path tertentu ke snapshot checkpoint sebelumnya (termasuk menyinkronkan deletedPaths untuk Daytona VM).",
            """{"type":"OBJECT","properties":{"checkpointId":{"type":"STRING","description":"ID atau label checkpoint, atau 'last_checkpoint' / 'baseline' (default 'last_checkpoint')."},"target":{"type":"STRING","description":"Alias opsional untuk checkpointId."},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional: daftar path file/folder tertentu untuk rollback selektif."}},"required":[]}""",
        ),
        toolDecl(
            "project_memory_read",
            "Baca Project Memory & konvensi proyek persisten dari ADAM.md, .adam/memory.json, CLAUDE.md, dan .cursorrules.",
            """{"type":"OBJECT","properties":{}}""",
        ),
        toolDecl(
            "project_memory_update",
            "Simpan keputusan arsitektur, konvensi kode, command build/test terverifikasi, atau catatan perbaikan bug ke ADAM.md dan .adam/memory.json (otomatis tersinkron ke Daytona VM).",
            """{"type":"OBJECT","properties":{"category":{"type":"STRING","enum":["architecture","conventions","commands","known_issues"],"description":"Kategori memori proyek."},"note":{"type":"STRING","description":"Ringkasan keputusan/konvensi/fix yang ringkas dan faktual."},"verifiedCommand":{"type":"STRING","description":"Opsional: command terminal yang sudah terbukti berjalan (mis. 'npm run test')."}},"required":["category","note"]}""",
        ),
        toolDecl(
            "workspace_self_review",
            "Audit kesiapan pra-delivery (skor 0-100): kelengkapan filesContract, ketercakupan apiContract, dependensi di package.json/requirements.txt multi-folder, modul orphan, serta higiene state error/loading UI.",
            """{"type":"OBJECT","properties":{}}""",
        ),
        toolDecl(
            "generate_web_asset",
            "Buat aset visual web bersih & siap pakai (ilustrasi hero, logo/monogram, favicon, avatar, ikon, atau pattern SVG berlapis; atau gambar raster AI jika format='raster') dan simpan langsung ke workspace & Daytona VM.",
            """{"type":"OBJECT","properties":{"targetPath":{"type":"STRING","description":"Path file aset tujuan, mis. 'public/assets/hero-illustration.svg' atau 'public/favicon.svg'."},"kind":{"type":"STRING","enum":["illustration","hero","logo","icon","avatar","favicon","pattern"],"description":"Jenis aset visual yang dibuat."},"prompt":{"type":"STRING","description":"Deskripsi konsep visual/domain untuk aset tersebut."},"format":{"type":"STRING","enum":["svg","raster"],"description":"Default 'svg' (tajam, responsif, 0 network failure). Set 'raster' untuk mencoba generasi gambar PNG AI dengan fallback SVG otomatis."},"title":{"type":"STRING","description":"Nama brand/label aksesibel SVG."},"primaryColor":{"type":"STRING","description":"Warna aksen utama hex (mis. '#0EA5E9')."},"secondaryColor":{"type":"STRING","description":"Warna aksen sekunder hex."},"bgColor":{"type":"STRING","description":"Warna latar hex."},"aspectRatio":{"type":"STRING","enum":["1:1","16:9","4:3","3:2"]}},"required":["kind","prompt"]}""",
        ),
    )
}

internal fun buildGitHubDeclarations(): List<JSONObject> = listOf(
    toolDecl("github_list_files", "Daftar file di GitHub repo terhubung.", """{"type":"OBJECT","properties":{"prefix":{"type":"STRING"}}}"""),
    toolDecl("github_read_file", "Membaca isi file bernomor baris dari GitHub repo (otomatis outlineMap bila besar).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
    toolDecl("github_search_code", "Mencari kode di GitHub repo terhubung dengan nomor baris & enclosing symbol.", """{"type":"OBJECT","properties":{"query":{"type":"STRING"}},"required":["query"]}"""),
)

internal fun buildDaytonaDeclarations(alreadyCloned: Boolean = false): List<JSONObject> = buildList {
    if (!alreadyCloned) {
        add(
            toolDecl(
                "sandbox_clone_github",
                "Clone repository GitHub ke Daytona VM + otomatis membangun indeks simbol & baris.",
                """{"type":"OBJECT","properties":{"owner":{"type":"STRING"},"repo":{"type":"STRING"},"branch":{"type":"STRING"},"forceReset":{"type":"BOOLEAN","description":"Set true hanya jika sengaja ingin menghapus & meng-clone ulang repo yang sudah ada di VM."}}}""",
            ),
        )
    }
    addAll(
        listOf(
            toolDecl(
                "sandbox_run_command",
                "Jalankan command bash di Daytona Cloud VM (otomatis mengaktifkan .venv/bin bila ada, mendukung cwd relatif & timeoutSec 10-300).",
                """{"type":"OBJECT","properties":{"command":{"type":"STRING"},"cwd":{"type":"STRING","description":"Opsional: subfolder relatif di dalam ~/adam-app (mis. 'backend' atau 'frontend')."},"timeoutSec":{"type":"INTEGER","description":"Opsional: timeout detik 10-300 (default 120)."}},"required":["command"]}""",
            ),
            toolDecl(
                "sandbox_check_project",
                "Jalankan typecheck (tsc --noEmit), ESLint (bila tersedia), production build (npm run build), compileall/pytest Python, atau test suite lintas Node/Python di Daytona VM lalu kembalikan daftar diagnostik terstruktur.",
                """{"type":"OBJECT","properties":{"checkType":{"type":"STRING","enum":["all","typecheck","lint","build","test"],"description":"Default 'all' (typecheck + eslint jika ada + build). Gunakan 'lint' untuk ESLint saja atau 'test' untuk npm test / pytest."},"subdir":{"type":"STRING","description":"Opsional: batasi pemeriksaan pada subfolder proyek tertentu (mis. 'frontend' atau 'backend')."},"command":{"type":"STRING","description":"Opsional: command custom pengganti."}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_start_preview",
                "Start dev server / Live Preview atau Deploy Direct Production Hosting (multi-stack frontend+backend unified reverse proxy + auto-restart supervisor + optional Always-On & Cloudflare Quick Tunnel) di Daytona VM.",
                """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port server (default 5173)."},"mode":{"type":"STRING","enum":["dev","production"],"description":"Gunakan 'dev' untuk Live HMR preview atau 'production' untuk build + reverse proxy terpadu + auto-restart supervisor."},"alwaysOn":{"type":"BOOLEAN","description":"Jika mode='production', set true agar Daytona VM diatur ke Always-On (autoStopInterval=0). Default true untuk production."},"makePublic":{"type":"BOOLEAN","description":"Set true agar URL preview Daytona dapat diakses publik (tanpa header token wajib)."},"startTunnel":{"type":"BOOLEAN","description":"Set true untuk sekaligus membuka Cloudflare Quick Tunnel (*.trycloudflare.com)."}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_capture_screenshot",
                "Tangkap screenshot visual asli di Daytona VM (default Desktop 1440x900 & Mobile 390x844) ke WebP ringan plus cek console/pageerror/httpErrors, horizontal overflow, dan peta section halaman (`discoveredSections`). Bisa men-scroll & membidik section/komponen/tab/modal tertentu. Panggil HANYA jika ada pembangunan/perubahan UI web, investigasi bug visual, atau permintaan screenshot/audit tampilan dari user (lewati untuk tugas backend/logika/tanya-jawab non-UI).",
                """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port server preview di VM (default 5173)."},"route":{"type":"STRING","description":"Path halaman yang akan difoto (default '/')."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop','mobile']. Tambahkan 'tablet' hanya saat mengaudit responsivitas tablet atau diminta user."},"phase":{"type":"STRING","enum":["before","after","check"],"description":"Gunakan 'before' sebelum perbaikan UI, 'after' sesudah perbaikan UI agar user mendapat perbandingan Before-After, atau 'check' untuk audit."},"comparisonGroup":{"type":"STRING","description":"ID grup opsional agar foto before & after berpasangan di UI."},"selector":{"type":"STRING","description":"CSS selector target section/komponen (mis. '#pricing', 'section.hero', '[role=dialog]'). Otomatis di-scroll ke tengah & tunggu animasi sebelum difoto."},"textTarget":{"type":"STRING","description":"Judul/teks section yang ingin dibidik (mis. 'Section A', 'Paket Harga', 'Testimoni'). Playwright otomatis mencari container section-nya dan men-scroll ke sana."},"scrollPercent":{"type":"INTEGER","description":"Alternatif scroll vertikal 0-100 persen bila ingin membidik area tengah/bawah halaman tanpa selector."},"captureScope":{"type":"STRING","enum":["auto","viewport","element","fullpage"],"description":"Default 'auto' (otomatis fokus ke target atau crop container bila lebih tinggi dari layar; 'element' = crop khusus elemen target; 'fullpage' = seluruh panjang halaman)."},"actions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","hover","fill","scroll_to","wait"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING"},"ms":{"type":"INTEGER"}}},"description":"Aksi interaksi pra-foto (mis. klik tab/tombol/modal sebelum screenshot diambil)."},"fullPage":{"type":"BOOLEAN","description":"Alias untuk captureScope='fullpage' (default false agar detail section tetap tajam)."},"reason":{"type":"STRING"}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_read_logs",
                "Baca log dev server, backend, listening ports, dan status PID proses aplikasi di Daytona VM untuk mendiagnosis crash runtime, port bentrok, atau error 500.",
                """{"type":"OBJECT","properties":{"lines":{"type":"INTEGER","description":"Jumlah baris log terakhir per file (10-400, default 120)."},"source":{"type":"STRING","enum":["all","dev","backend","npm"],"description":"Sumber log: 'all', 'dev' (/tmp/adam-dev.log), 'backend', atau 'npm'."}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_e2e_verify",
                "Jalankan verifikasi fungsional End-to-End (E2E) di browser Chromium Playwright nyata (desktop/mobile, alur klik/isi/reload/goto, cek DOM/teks/jumlah elemen/atribut/CSS/error runtime) serta smoke-test API lokal berantai (headers, JSON keys/subset match, & ekstraksi token/ID {{var}}). Otomatis melampirkan log server jika terjadi error 500/API.",
                """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port frontend/app di VM (default 5173)."},"apiPort":{"type":"INTEGER","description":"Port backend API lokal opsional jika berbeda dari port frontend."},"route":{"type":"STRING","description":"Path halaman awal yang diuji (default '/')."},"mode":{"type":"STRING","enum":["auto","full","api_only"],"description":"Default 'auto' (otomatis melewati browser jika hanya mengirim apiChecks tanpa steps/assertions). Gunakan 'api_only' khusus backend murni atau 'full' untuk browser + API."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop']. Isi ['desktop','mobile'] untuk menguji alur E2E di kedua ukuran layar."},"steps":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","fill","clear","check","uncheck","hover","scroll_to","wait","wait_for","select","press","goto","reload"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING"},"ms":{"type":"INTEGER"}},"required":["type"]},"description":"Urutan aksi E2E (termasuk 'reload' untuk uji persistensi data & 'goto' untuk pindah rute)."},"assertions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["textVisible","textAbsent","selectorVisible","selectorHidden","urlContains","valueEquals","elementCount","hasClass","attributeEquals"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"expected":{"type":"STRING"}},"required":["type"]},"description":"Assertion UI/DOM (elementCount mendukung '3' atau '>=1', attributeEquals memakai text=nama atribut)."},"apiChecks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"method":{"type":"STRING","enum":["GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS"]},"path":{"type":"STRING","description":"Path relatif API lokal mulai '/', mendukung interpolasi '{{varName}}' dari extract sebelumnya."},"expectedStatus":{"type":"INTEGER","description":"Kode HTTP yang diharapkan (default 200; <=0 berarti 2xx apa saja)."},"headers":{"type":"OBJECT","description":"Header HTTP opsional (mis. Authorization: Bearer {{token}})."},"bodyContains":{"type":"STRING"},"jsonBody":{"type":"STRING"},"jsonHasKeys":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar dot-path key JSON yang wajib ada di respons (mis. ['token','user.id'])."},"jsonContains":{"type":"STRING","description":"String JSON berisi pasangan key-value yang wajib cocok pada respons JSON."},"extract":{"type":"OBJECT","description":"Ekstrak nilai dari respons JSON ke variabel untuk langkah berikutnya (mis. {'token':'accessToken','itemId':'data.id'})."}},"required":["path"]},"description":"Daftar smoke-test & chaining endpoint HTTP API lokal VM."},"failOnBrowserErrors":{"type":"BOOLEAN","description":"Default true: gagalkan E2E jika ada console.error, uncaught pageerror, atau HTTP >=400."},"failOnDomIssues":{"type":"BOOLEAN","description":"Default true: gagalkan E2E browser jika ditemukan gambar rusak, overflow horizontal, atau CLS > 0.25."}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_env",
                "Kelola environment variables `.env` langsung di Daytona VM (`list` menampilkan key & nilai termasking aman; `set` memperbarui/menambah key; `unset` menghapus key).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["list","set","unset"],"description":"Aksi: 'list' (nilai selalu dimasking), 'set', atau 'unset'."},"vars":{"type":"OBJECT","description":"Objek pasangan key-value string untuk action='set'."},"keys":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar nama variabel untuk action='unset'."},"targetFile":{"type":"STRING","description":"File env tujuan relatif terhadap ~/adam-app (default '.env', mis. 'backend/.env')."}},"required":["action"]}""",
            ),
            toolDecl(
                "sandbox_process_control",
                "Kontrol proses server/hosting & port di Daytona VM (`status` inspeksi telemetry/PID/ports; `restart` muat ulang server dev/production; `stop` hentikan server; `tunnel` buka Cloudflare Quick Tunnel).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["status","restart","stop","tunnel"]},"port":{"type":"INTEGER","description":"Port target server di VM (default mengikuti selectedPort workspace)."}},"required":["action"]}""",
            ),
            toolDecl(
                "sandbox_install_packages",
                "Pasang dependency npm atau pip secara tervalidasi di Daytona VM lalu sinkronkan kembali package.json / requirements.txt dan tree file VM ke workspace.",
                """{"type":"OBJECT","properties":{"manager":{"type":"STRING","enum":["npm","pip"]},"packages":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar nama/versi paket tervalidasi (mis. ['zod','axios'] atau ['fastapi','uvicorn'])."},"dev":{"type":"BOOLEAN","description":"Untuk manager='npm', pasang sebagai devDependencies (--save-dev)."},"subdir":{"type":"STRING","description":"Opsional: subfolder relatif proyek (mis. 'frontend' atau 'backend')."}},"required":["manager","packages"]}""",
            ),
            toolDecl(
                "sandbox_git",
                "Operasi Git langsung di repositori Daytona VM (`status`, `diff`, `log`, `branch`, `checkout`, `commit`, `push` dengan token sementara aman tanpa menyimpan token ke .git/config).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["status","diff","log","branch","checkout","commit","push"]},"message":{"type":"STRING","description":"Pesan commit untuk action='commit'."},"branch":{"type":"STRING","description":"Nama branch untuk 'branch' atau 'checkout'."},"create":{"type":"BOOLEAN","description":"Untuk 'checkout' atau 'branch': buat branch baru."},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional: daftar path relatif untuk 'diff' atau 'commit'."},"limit":{"type":"INTEGER","description":"Jumlah entri untuk 'log' (default 10)."}},"required":["action"]}""",
            ),
            toolDecl(
                "sandbox_db_inspect",
                "Inspeksi database SQLite di Daytona VM secara READ-ONLY mutlak (`tables`, `schema`, atau `query` SELECT/WITH/PRAGMA table_info/EXPLAIN saja; otomatis mendeteksi *.db/*.sqlite/*.sqlite3).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["tables","schema","query"]},"dbPath":{"type":"STRING","description":"Opsional: path relatif file SQLite di ~/adam-app (otomatis terdeteksi jika kosong)."},"sql":{"type":"STRING","description":"Kueri SQL read-only (hanya SELECT / WITH ... SELECT / PRAGMA table_info / EXPLAIN) untuk action='query'."}},"required":["action"]}""",
            ),
            toolDecl(
                "sandbox_sync_vm",
                "Sinkronisasi dua arah eksplisit antara Daytona VM dan Virtual Workspace (`pull` menarik tree VM + path tertentu yang melampaui batas 500 file; `push` mengirim perubahan lokal ke VM).",
                """{"type":"OBJECT","properties":{"direction":{"type":"STRING","enum":["pull","push"]},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional untuk 'pull': daftar path spesifik di VM untuk ditarik langsung bahkan jika repo >500 file."},"dir":{"type":"STRING","description":"Opsional: filter subfolder saat pull."},"force":{"type":"BOOLEAN","description":"Untuk 'push': paksa sinkronisasi penuh."}},"required":["direction"]}""",
            ),
        ),
    )
}

internal fun buildWebResearchDeclarations(): List<JSONObject> = listOf(
    toolDecl(
        "web_search_docs",
        "Cari dokumentasi library/framework terbaru, API changelog, atau referensi error teknis secara langsung melalui Google Search grounding.",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Kata kunci pencarian dokumentasi/library/error spesifik (mis. 'tailwindcss v4 vite plugin config')."}},"required":["query"]}""",
    ),
    toolDecl(
        "web_fetch_url",
        "Ambil dan ekstrak teks bersih dari halaman dokumentasi web publik (HTTP/HTTPS) untuk membaca detail API atau contoh kode resmi.",
        """{"type":"OBJECT","properties":{"url":{"type":"STRING","description":"URL publik http/https yang akan dibaca."},"maxChars":{"type":"INTEGER","description":"Batas karakter per bacaan (500-12000, default 10000)."},"offsetChars":{"type":"INTEGER","description":"Offset karakter awal untuk paginasi halaman panjang (default 0)."}},"required":["url"]}""",
    ),
)

internal fun buildSubAgentDeclarations(): List<JSONObject> = listOf(
    toolDecl(
        "delegate_subagent",
        "Delegasikan tugas inspeksi, audit keamanan, perencanaan modul, QA verify, atau implementasi modul terisolasi (`worker_implementer` dengan scopePaths) ke sub-agent spesialis di context window terpisah.",
        """{"type":"OBJECT","properties":{"role":{"type":"STRING","enum":["code_explorer","security_auditor","architect_planner","qa_reviewer","worker_implementer"],"description":"Peran spesialis sub-agent. Role read-only: code_explorer, security_auditor, architect_planner, qa_reviewer. Role tulis terisolasi: worker_implementer (WAJIB isi scopePaths)."},"goal":{"type":"STRING","description":"Tujuan spesifik yang harus diaudit/dianalisis/dikerjakan sub-agent."},"scopePaths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar file/folder prioritas (wajib diisi jika role='worker_implementer')."},"maxRounds":{"type":"INTEGER","description":"Batas putaran eksekusi sub-agent (2-8, default 5)."}},"required":["role","goal"]}""",
    ),
)

private fun toolDecl(name: String, desc: String, paramsJson: String): JSONObject {
    return JSONObject()
        .put("name", name)
        .put("description", desc)
        .put("parameters", JSONObject(paramsJson))
}
