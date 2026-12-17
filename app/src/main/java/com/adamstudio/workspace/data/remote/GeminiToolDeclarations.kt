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
    name == "workspace_verify_project" || name == "sandbox_check_project" -> {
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
    name == "sandbox_server" -> {
        val act = a.optString("action").trim().lowercase().ifBlank {
            if (a.optString("mode").equals("production", ignoreCase = true)) "start_production" else "start_dev"
        }
        val port = if (a.has("port")) " :${a.optInt("port")}" else ""
        "$act$port"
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
    name == "sandbox_render_remotion" -> {
        val comp = a.optString("compositionId", "MainVideo").ifBlank { "MainVideo" }
        val rtype = a.optString("renderType", "video").lowercase()
        val fmt = if (rtype == "still") "still png" else a.optString("codec", "h264").ifBlank { "h264" }
        "$comp ($fmt)"
    }
    name == "generate_remotion_audio" -> {
        val kind = a.optString("kind", "bgm").ifBlank { "bgm" }
        val style = a.optString("style", "").ifBlank { kind }
        val target = WorkspaceEngine.normalizeWorkspacePath(a.optString("targetPath")).ifBlank { "public/audio/$kind-$style.wav" }
        "$kind: $target"
    }
    name == "web_research" -> {
        val act = a.optString("action").trim().lowercase().ifBlank {
            if (a.optString("url").isNotBlank()) "fetch" else "search"
        }
        if (act == "fetch") {
            a.optString("url").take(50).ifBlank { name }
        } else {
            "\"${a.optString("query").take(45)}\""
        }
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
        val kind = a.optString("kind", "all")
        val q = a.optString("query").ifBlank { a.optString("pattern") }
        val dir = WorkspaceEngine.normalizeWorkspacePath(a.optString("dir"))
        when {
            kind == "tree" || (q.isBlank() && dir.isNotBlank()) -> "tree ${dir.ifBlank { "/" }}"
            q.isBlank() -> "tree /"
            else -> "\"${q.take(45)}\""
        }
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
    name == "workspace_read_files" -> {
        val arr = a.optJSONArray("files")
        if (arr != null && arr.length() > 0) {
            if (arr.length() == 1) {
                val item = arr.optJSONObject(0)
                val p = WorkspaceEngine.normalizeWorkspacePath(item?.optString("path").orEmpty()).ifBlank { name }
                val sym = item?.optString("symbolName").orEmpty().trim()
                val outlineOnly = item?.optBoolean("outlineOnly", false) == true
                when {
                    outlineOnly -> "$p (outline)"
                    sym.isNotBlank() -> "$p#$sym"
                    item?.has("startLine") == true || item?.has("endLine") == true -> {
                        val s = if (item.has("startLine")) item.optInt("startLine") else 1
                        val e = if (item.has("endLine")) item.optInt("endLine").toString() else "end"
                        "$p:$s-$e"
                    }
                    else -> p
                }
            } else {
                "${arr.length()} file (batch)"
            }
        } else {
            val single = WorkspaceEngine.normalizeWorkspacePath(a.optString("path"))
            single.ifBlank { "0 file (batch)" }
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
        val arr = a.optJSONArray("files")
        if (arr != null && arr.length() > 0) {
            if (arr.length() == 1) {
                val item = arr.optJSONObject(0)
                val p = WorkspaceEngine.normalizeWorkspacePath(item?.optString("path").orEmpty()).ifBlank { name }
                if (item?.optBoolean("delete", false) == true) "del $p" else p
            } else {
                "${arr.length()} file (batch)"
            }
        } else {
            WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { "0 file (batch)" }
        }
    }
    name == "workspace_patch_files" -> {
        val arr = a.optJSONArray("files")
        if (arr != null && arr.length() > 0) {
            if (arr.length() == 1) {
                WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(0)?.optString("path").orEmpty()).ifBlank { name }
            } else {
                "${arr.length()} file (batch patch)"
            }
        } else {
            WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { "0 file (batch patch)" }
        }
    }
    name == "workspace_write_file" || name == "workspace_patch_file" || name == "workspace_delete_file" ->
        WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
    name == "emergent_plan" -> {
        val act = a.optString("action").trim().lowercase().ifBlank {
            if (a.optString("taskId").isNotBlank()) "update_task" else "set"
        }
        if (act == "update_task") {
            "${a.optString("taskId")}:${a.optString("status")}"
        } else {
            a.optString("title", "Emergent Plan").take(40)
        }
    }
    name == "emergent_update_task" -> "${a.optString("taskId")}:${a.optString("status")}"
    name == "workspace_snapshot" -> {
        val act = a.optString("action", "diff").trim().lowercase()
        when (act) {
            "checkpoint" -> "cp: ${a.optString("label", "safe-checkpoint").ifBlank { "safe-checkpoint" }.take(35)}"
            "rollback" -> "rb: " + a.optString("checkpointId").ifBlank { a.optString("target", "last_checkpoint") }.ifBlank { "last_checkpoint" }
            else -> {
                val tgt = a.optString("against", "baseline").ifBlank { "baseline" }
                val p = WorkspaceEngine.normalizeWorkspacePath(a.optString("path"))
                if (p.isNotBlank()) "diff vs $tgt ($p)" else "diff vs $tgt"
            }
        }
    }
    name == "workspace_checkpoint" -> "cp: ${a.optString("label", "safe-checkpoint").ifBlank { "safe-checkpoint" }.take(35)}"
    name == "workspace_diff" -> {
        val tgt = a.optString("against", "baseline").ifBlank { "baseline" }
        val p = WorkspaceEngine.normalizeWorkspacePath(a.optString("path"))
        if (p.isNotBlank()) "vs $tgt ($p)" else "vs $tgt"
    }
    name == "workspace_rollback" ->
        a.optString("checkpointId").ifBlank { a.optString("target", "last_checkpoint") }.ifBlank { "last_checkpoint" }
    name == "project_memory" -> {
        val act = a.optString("action").trim().lowercase().ifBlank {
            if (a.optString("note").isNotBlank()) "update" else "read"
        }
        if (act == "update") {
            "update (${a.optString("category", "conventions").ifBlank { "conventions" }})"
        } else {
            "read ADAM.md / memory.json"
        }
    }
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
        "Cari lokasi simbol (class/fungsi/hook dengan Lstart-Lend), baris kode, atau nama file di repo GitHub, VM Daytona, workspace, dan lampiran; atau daftar seluruh struktur file (`kind='tree'`, `query` opsional).",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fungsi/class/variabel, potongan kode, regex, atau fragmen path file. Opsional jika kind='tree'."},"dir":{"type":"STRING","description":"Opsional: filter subfolder seperti src/components"},"kind":{"type":"STRING","enum":["all","symbol","text","file","tree"],"description":"Default 'all'. Gunakan 'symbol' untuk definisi fungsi/class, atau 'tree' untuk daftar struktur file workspace/VM."},"isRegex":{"type":"BOOLEAN"},"includeSnippet":{"type":"BOOLEAN"}},"required":[]}""",
    ),
    toolDecl(
        "workspace_read_files",
        "Baca hingga 16 file sekaligus dalam 1 batch paralel (file penuh <1.500 baris, rentang `startLine`/`endLine`, isi penuh satu `symbolName` di file 5.000+ baris, atau peta simbol `outlineOnly=true`).",
        """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"symbolName":{"type":"STRING","description":"Opsional: baca satu fungsi/komponen/class secara utuh beserta header imports tanpa paginasi."},"contextLines":{"type":"INTEGER","description":"Opsional bersama symbolName (default 6)."},"outlineOnly":{"type":"BOOLEAN","description":"Opsional: jika true, kembalikan daftar simbol + Lstart-Lend tanpa isi file penuh."},"query":{"type":"STRING","description":"Opsional filter nama simbol saat outlineOnly=true."}},"required":["path"]}}},"required":["files"]}""",
    ),
)

internal fun buildWorkspaceDeclarations(
    includeInit: Boolean = true,
    includeAssets: Boolean = true,
    includeRemotionAudio: Boolean = false,
): List<JSONObject> {
    val initTemplateEnum = """["vite-react-ts","vite-vanilla-ts","remotion","nextjs-app","fullstack-vite-express","fullstack-vite-sqlite","node-express-api","python-fastapi","static-html"]"""
    val initDesc = "Scaffold proyek baru sekaligus dalam 1 langkah via CLI resmi di Daytona VM (npm/pip) atau template HTML yang disinkronkan ke Daytona VM. Mendukung SPA (`vite-react-ts`, `vite-vanilla-ts`, `static-html`), Video Motion Graphics Remotion 4 (`remotion` dengan `@remotion/cli`, `@remotion/player`, `@remotion/transitions`, & `npx remotion render`), SSR (`nextjs-app`), fullstack (`fullstack-vite-express`, `fullstack-vite-sqlite` dengan DB SQLite persisten + Vitest), dan backend API (`node-express-api`, `python-fastapi`). Gunakan ini daripada menulis package.json/vite.config/tsconfig/requirements.txt satu per satu."
    return buildList {
        add(
            toolDecl(
                "emergent_ask_clarification",
                "Tampilkan kartu pertanyaan interaktif + rekomendasi AI.",
                """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"subtitle":{"type":"STRING"},"recommendation":{"type":"STRING"},"questions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"question":{"type":"STRING"},"type":{"type":"STRING"},"placeholder":{"type":"STRING"},"allowCustomInput":{"type":"BOOLEAN"},"options":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"label":{"type":"STRING"},"description":{"type":"STRING"},"recommended":{"type":"BOOLEAN"}},"required":["id","label"]}}},"required":["id","question","type"]}}},"required":["title","questions"]}""",
            ),
        )
        add(
            toolDecl(
                "emergent_plan",
                "Kelola Emergent Plan Card: `action='set'` untuk menetapkan Blueprint Plan + kontrak arsitektur (`filesContract`, `architectureNotes`, `designContract`, `apiContract`) dan daftar task (gunakan `mode='merge'` agar progres completed aman); `action='update_task'` untuk memperbarui status satu `taskId`.",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["set","update_task"],"description":"'set' untuk membuat/merge blueprint plan; 'update_task' untuk update progres task."},"title":{"type":"STRING"},"summary":{"type":"STRING"},"mode":{"type":"STRING","enum":["merge","replace"]},"stack":{"type":"ARRAY","items":{"type":"STRING"}},"filesContract":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar path file target yang akan dibuat/diubah agar konsisten antar putaran."},"architectureNotes":{"type":"STRING","description":"Kontrak tipe data bersama, struktur state/rute, & struktur modul."},"designContract":{"type":"STRING","description":"Kontrak visual unik domain: arketipe desain, palet Light & Dark Mode + gradien 2-warna halus (bila cocok), font pairing & icon set, strategi komponen custom vs package, serta signature animasi & transisi Light/Dark toggle."},"apiContract":{"type":"STRING","description":"Kontrak endpoint REST/API, skema request/response JSON, & model data backend-frontend."},"status":{"type":"STRING","description":"Untuk action='set': 'planning'|'building'|'verifying'|'ready'|'error'. Untuk action='update_task': 'pending'|'in_progress'|'completed'|'failed'."},"tasks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"title":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"detail":{"type":"STRING"}},"required":["id","title","status"]}},"taskId":{"type":"STRING","description":"Untuk action='update_task': ID task target."},"planStatus":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"detail":{"type":"STRING"}},"required":["action"]}""",
            ),
        )
        if (includeInit) {
            add(
                toolDecl(
                    "workspace_init_project",
                    initDesc,
                    """{"type":"OBJECT","properties":{"template":{"type":"STRING","enum":$initTemplateEnum,"description":"Pilih template sesuai arsitektur proyek."},"projectTitle":{"type":"STRING","description":"Judul proyek untuk <title>, SEO, dan metadata."},"lang":{"type":"STRING","description":"Opsional: kode bahasa BCP-47 untuk <html lang> (mis. 'id', 'en'); otomatis terdeteksi dari bahasa prompt jika dikosongkan."},"designArchetype":{"type":"STRING","enum":["neutral","editorial-serif","precision-saas","warm-organic","swiss-grid","fintech-dark","playful-consumer"],"description":"Opsional: arketipe desain starter (font Google Fonts pairing, palet Light/Dark Mode, radius, dan favicon) yang langsung cocok dengan karakter domain proyek."},"extraDependencies":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional & adaptif: daftar paket npm/pip modern APA SAJA (TIDAK ADA whitelist/blacklist) yang memang tepat guna untuk proyek ini—jangan pasang paket yang tidak dibutuhkan bila CSS modern & custom component lebih bersih."},"installDeps":{"type":"BOOLEAN","description":"Default true: jalankan npm/pip install di Daytona VM saat init."},"overwrite":{"type":"BOOLEAN","description":"Default false: hanya isi file yang belum ada. Set true untuk reset bersih file proyek saat ganti stack/template (mempertahankan ADAM.md/.adam)."}},"required":["template"]}""",
                ),
            )
        }
        add(
            toolDecl(
                "workspace_write_files",
                "Buat, timpa lengkap (tanpa placeholder), atau hapus (`delete=true`) hingga 16 file sekaligus dalam 1 putaran dan langsung tersinkron ke Daytona VM.",
                """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING","description":"Isi file lengkap; abaikan jika delete=true."},"delete":{"type":"BOOLEAN","description":"Set true untuk menghapus file ini dari workspace & Daytona VM."}},"required":["path"]}}},"required":["files"]}""",
            ),
        )
        add(
            toolDecl(
                "workspace_patch_files",
                "Terapkan edit bedah (hunk `search`/`replace` atau `startLine`/`endLine` atau `patches[]`) ke 1 hingga 16 file secara atomik (fallback baca otomatis dari Daytona VM bila belum tersinkron ke IDE).",
                """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"},"patches":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["replace"]}}},"required":["path"]}}},"required":["files"]}""",
            ),
        )
        add(
            toolDecl(
                "workspace_verify_project",
                "Verifikasi proyek & Self-Review terpadu: `checkType='all'` (default: validasi statis + `tsc`/ESLint/`npm run build`/Python `compileall` di VM + audit bundle + `selfReview` skor 0-100 kelengkapan kontrak/dependensi/orphan); atau `'static'` (audit self-review cepat), `'typecheck'`, `'lint'`, `'build'`, `'test'` (`npm test`/`pytest`).",
                """{"type":"OBJECT","properties":{"checkType":{"type":"STRING","enum":["all","static","typecheck","lint","build","test"],"description":"Default 'all'. Gunakan 'test' untuk menjalankan suite unit/integrasi, 'static' untuk audit kontrak & orphan cepat."},"subdir":{"type":"STRING","description":"Opsional: batasi cek pada subfolder (mis. 'frontend' atau 'backend')."},"command":{"type":"STRING","description":"Opsional: command check custom di VM."}},"required":[]}""",
            ),
        )
        add(
            toolDecl(
                "workspace_snapshot",
                "Kelola snapshot in-memory aman sebelum/sesudah refactor besar: `checkpoint` (simpan snapshot), `diff` (tampilkan unified diff vs baseline/checkpoint), `rollback` (pulihkan seluruh atau subset `paths` ke checkpoint & sinkron ke Daytona VM).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["checkpoint","diff","rollback"]},"label":{"type":"STRING","description":"Untuk action='checkpoint': nama singkat snapshot (mis. 'before-auth-refactor')."},"against":{"type":"STRING","description":"Untuk action='diff': 'baseline', 'last_checkpoint', atau ID/label checkpoint (default 'baseline')."},"path":{"type":"STRING","description":"Untuk action='diff': filter path file/subfolder."},"checkpointId":{"type":"STRING","description":"Untuk action='rollback': ID/label checkpoint, 'last_checkpoint', atau 'last_verified_green'/'baseline'."},"target":{"type":"STRING","description":"Alias opsional untuk checkpointId."},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Untuk action='rollback': daftar path selektif."}},"required":["action"]}""",
            ),
        )
        add(
            toolDecl(
                "project_memory",
                "Baca atau perbarui Project Memory persisten (`ADAM.md`, `.adam/memory.json`, `CLAUDE.md`, `.cursorrules`): `action='read'` untuk membaca; `action='update'` untuk menyimpan keputusan arsitektur/konvensi/command/fix yang langsung tersinkron ke Daytona VM.",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["read","update"]},"category":{"type":"STRING","enum":["architecture","conventions","commands","known_issues"],"description":"Wajib untuk action='update'."},"note":{"type":"STRING","description":"Wajib untuk action='update': ringkasan faktual keputusan/konvensi/fix."},"verifiedCommand":{"type":"STRING","description":"Opsional untuk action='update': command build/test yang terverifikasi."}},"required":["action"]}""",
            ),
        )
        if (includeAssets) {
            add(
                toolDecl(
                    "generate_web_asset",
                    "Buat aset visual web bersih & siap pakai (ilustrasi hero, logo/monogram, favicon, avatar, ikon, atau pattern SVG berlapis; atau gambar raster AI jika format='raster') dan simpan langsung ke workspace & Daytona VM.",
                    """{"type":"OBJECT","properties":{"targetPath":{"type":"STRING","description":"Path file aset tujuan, mis. 'public/assets/hero.webp', 'public/assets/product.png', atau 'public/favicon.svg'."},"kind":{"type":"STRING","enum":["illustration","hero","logo","icon","avatar","favicon","pattern"],"description":"Jenis aset visual yang dibuat."},"prompt":{"type":"STRING","description":"Deskripsi konsep visual/domain untuk aset tersebut."},"format":{"type":"STRING","enum":["svg","raster"],"description":"Gunakan 'raster' untuk foto hero/editorial/produk fotorealistik (otomatis terkompresi WebP dengan fallback SVG bila model gagal). Gunakan 'svg' untuk logo, favicon, ikon, pattern, dan diagram. Jika dikosongkan, otomatis 'raster' untuk ekstensi .png/.webp/.jpg."},"title":{"type":"STRING","description":"Nama brand/label aksesibel SVG."},"primaryColor":{"type":"STRING","description":"Warna aksen utama hex (mis. '#0EA5E9')."},"secondaryColor":{"type":"STRING","description":"Warna aksen sekunder hex."},"bgColor":{"type":"STRING","description":"Warna latar hex (wajib sesuaikan dengan tema terang/gelap aktif saat memakai format='svg' agar kontras kartu SVG adaptif)."},"aspectRatio":{"type":"STRING","enum":["1:1","16:9","4:3","3:2"]}},"required":["kind","prompt"]}""",
                ),
            )
        }
        if (includeRemotionAudio) {
            add(
                toolDecl(
                    "generate_remotion_audio",
                    "Buat file audio WAV siap-pakai untuk video Remotion (`bgm` musik latar ritmis, `sfx` efek transisi/pop/chime/bass-drop/tick, atau `voiceover` narasi Gemini TTS + timing captions otomatis di `src/remotion/captions.ts`) dan simpan langsung ke `public/audio/` serta sinkronkan ke VM sebagai biner WAV asli untuk `<Audio src={staticFile(...)} />`.",
                    """{"type":"OBJECT","properties":{"kind":{"type":"STRING","enum":["bgm","sfx","voiceover"],"description":"Jenis audio: 'bgm' (musik latar loop), 'sfx' (efek suara singkat), atau 'voiceover' (narasi suara AI TTS + subtitle timing)."},"style":{"type":"STRING","enum":["tech-pulse","cinematic-rise","lofi-chill","upbeat-pop","whoosh","pop","chime","bass-drop","tick"],"description":"Untuk kind='bgm': tech-pulse|cinematic-rise|lofi-chill|upbeat-pop. Untuk kind='sfx': whoosh|pop|chime|bass-drop|tick."},"text":{"type":"STRING","description":"Wajib jika kind='voiceover': naskah narasi voiceover yang akan diucapkan oleh Gemini TTS."},"voiceName":{"type":"STRING","enum":["Kore","Puck","Charon","Fenrir","Aoede","Zephyr"],"description":"Karakter suara Gemini TTS untuk voiceover (default 'Kore')."},"durationSec":{"type":"NUMBER","description":"Durasi target detik untuk bgm/sfx (bgm 2-30 detik, default 8.0; sfx 0.25-2.0 detik)."},"targetPath":{"type":"STRING","description":"Opsional: path tujuan di workspace, mis. 'public/audio/bgm-custom.wav' atau 'public/audio/vo-intro.wav'."},"generateCaptionsTs":{"type":"BOOLEAN","description":"Default true untuk voiceover: otomatis buat/update 'src/remotion/captions.ts' berisi timing kata & frame."},"fps":{"type":"INTEGER","description":"FPS target untuk kalkulasi frame captions (default 30)."}},"required":["kind"]}""",
                ),
            )
        }
    }
}

internal fun buildGitHubDeclarations(): List<JSONObject> = listOf(
    toolDecl("github_list_files", "Daftar file di GitHub repo terhubung.", """{"type":"OBJECT","properties":{"prefix":{"type":"STRING"}}}"""),
    toolDecl("github_read_file", "Membaca isi file bernomor baris dari GitHub repo (otomatis outlineMap bila besar).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
    toolDecl("github_search_code", "Mencari kode di GitHub repo terhubung dengan nomor baris & enclosing symbol.", """{"type":"OBJECT","properties":{"query":{"type":"STRING"}},"required":["query"]}"""),
)

internal fun buildDaytonaDeclarations(
    alreadyCloned: Boolean = false,
    includeGit: Boolean = true,
    includeDb: Boolean = true,
    includeSyncVm: Boolean = true,
    includeRemotionRender: Boolean = false,
): List<JSONObject> = buildList {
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
                "sandbox_server",
                "Kelola server Live Preview, Production Hosting (reverse proxy + supervisor), dan proses/port VM: `start_dev` (Live HMR), `start_production` (build + reverse proxy + auto-restart + Always-On/Public/Tunnel), `status` (telemetry/PID/ports), `restart`, `stop`, atau `tunnel` (Cloudflare Quick Tunnel).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["start_dev","start_production","status","restart","stop","tunnel"],"description":"Operasi server/hosting di Daytona VM."},"port":{"type":"INTEGER","description":"Port server (default 5173)."},"alwaysOn":{"type":"BOOLEAN","description":"Untuk action='start_production': atur Daytona VM Always-On (autoStopInterval=0). Default true."},"makePublic":{"type":"BOOLEAN","description":"Agar URL preview Daytona dapat diakses publik."},"startTunnel":{"type":"BOOLEAN","description":"Untuk action='start_production': sekalian buka Cloudflare Quick Tunnel."}},"required":["action"]}""",
            ),
            toolDecl(
                "sandbox_capture_screenshot",
                "Tangkap screenshot visual asli di Daytona VM (default Desktop 1440x900 + varian tema alternatif/scroll tengah bila relevan & Mobile 390x844) lewat Playwright terkompresi WebP plus cek console/pageerror/httpErrors, horizontal overflow, kontrol HTML mentah, scrollbar, kontras WCAG (termasuk oklch/color-mix), dan peta section halaman (`discoveredSections`) untuk kritik estetika & UX perfeksionis. Panggil HANYA jika ada pembangunan/perubahan UI web, investigasi bug visual, atau permintaan screenshot/audit tampilan dari user (lewati untuk tugas backend/logika/tanya-jawab non-UI).",
                """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port server preview di VM (default 5173)."},"route":{"type":"STRING","description":"Path halaman yang akan difoto (default '/')."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop','mobile']. Tambahkan 'tablet' hanya saat mengaudit responsivitas tablet atau diminta user."},"phase":{"type":"STRING","enum":["before","after","check"],"description":"Gunakan 'before' sebelum perbaikan UI, 'after' sesudah perbaikan UI agar user mendapat perbandingan Before-After, atau 'check' untuk audit."},"comparisonGroup":{"type":"STRING","description":"ID grup opsional agar foto before & after berpasangan di UI."},"selector":{"type":"STRING","description":"CSS selector target section/komponen (mis. '#pricing', 'section.hero', '[role=dialog]'). Otomatis di-scroll ke tengah & tunggu animasi sebelum difoto."},"textTarget":{"type":"STRING","description":"Judul/teks section yang ingin dibidik (mis. 'Section A', 'Paket Harga', 'Testimoni'). Playwright otomatis mencari container section-nya dan men-scroll ke sana."},"scrollPercent":{"type":"INTEGER","description":"Alternatif scroll vertikal 0-100 persen bila ingin membidik area tengah/bawah halaman tanpa selector."},"captureScope":{"type":"STRING","enum":["auto","viewport","element","fullpage"],"description":"Default 'auto' (otomatis fokus ke target atau crop container bila lebih tinggi dari layar; 'element' = crop khusus elemen target; 'fullpage' = seluruh panjang halaman)."},"actions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","hover","fill","scroll_to","wait"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING"},"ms":{"type":"INTEGER"}}},"description":"Aksi interaksi pra-foto (mis. klik tab/tombol/modal sebelum screenshot diambil)."},"fullPage":{"type":"BOOLEAN","description":"Alias untuk captureScope='fullpage' (default false agar detail section tetap tajam)."},"auditVariants":{"type":"BOOLEAN","description":"Default true: pada desktop audit awal tanpa target, otomatis tangkap juga preview tema alternatif (Light/Dark) dan scroll area tengah halaman agar seluruh komposisi teraudit."},"reason":{"type":"STRING"}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_read_logs",
                "Baca log dev server, backend, listening ports, dan status PID proses aplikasi di Daytona VM untuk mendiagnosis crash runtime, port bentrok, atau error 500.",
                """{"type":"OBJECT","properties":{"lines":{"type":"INTEGER","description":"Jumlah baris log terakhir per file (10-400, default 120)."},"source":{"type":"STRING","enum":["all","dev","backend","npm"],"description":"Sumber log: 'all', 'dev' (/tmp/adam-dev.log), 'backend', atau 'npm'."}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_e2e_verify",
                "Jalankan verifikasi fungsional End-to-End (E2E) di browser Chromium Playwright nyata (desktop/mobile, alur klik/isi/reload/goto/assert mid-flow, cek DOM/teks/jumlah elemen/atribut/CSS/error runtime, token isolasi {{runId}}/{{viewport}}) serta smoke-test API lokal berantai (cookie jar otomatis, headers, JSON keys/subset match, & ekstraksi token/ID {{var}}). Otomatis melampirkan log server jika terjadi error 500/API.",
                """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port frontend/app di VM (default 5173)."},"apiPort":{"type":"INTEGER","description":"Port backend API lokal opsional jika berbeda dari port frontend."},"route":{"type":"STRING","description":"Path halaman awal yang diuji (default '/')."},"mode":{"type":"STRING","enum":["auto","full","api_only"],"description":"Default 'auto' (otomatis melewati browser jika hanya mengirim apiChecks tanpa steps/assertions). Gunakan 'api_only' khusus backend murni atau 'full' untuk browser + API."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop']. Isi ['desktop','mobile'] untuk menguji alur E2E di kedua ukuran layar."},"steps":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","fill","clear","check","uncheck","hover","scroll_to","wait","wait_for","select","press","goto","reload","assert"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING","description":"Nilai input/key/url, mendukung placeholder {{runId}}, {{timestamp}}, {{viewport}}."},"ms":{"type":"INTEGER"},"assertType":{"type":"STRING","enum":["textVisible","textAbsent","selectorVisible","selectorHidden","urlContains","valueEquals","elementCount","hasClass","attributeEquals"],"description":"Khusus untuk step type='assert' (interleaved assertion di tengah alur)."},"expected":{"type":"STRING","description":"Nilai pembanding untuk step type='assert'."}},"required":["type"]},"description":"Urutan aksi E2E (mendukung 'reload', 'goto', serta 'assert' mid-flow dan placeholder {{runId}}/{{viewport}})."},"assertions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["textVisible","textAbsent","selectorVisible","selectorHidden","urlContains","valueEquals","elementCount","hasClass","attributeEquals"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"expected":{"type":"STRING"}},"required":["type"]},"description":"Assertion UI/DOM akhir (elementCount mendukung '3' atau '>=1', attributeEquals memakai text=nama atribut)."},"apiChecks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"method":{"type":"STRING","enum":["GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS"]},"path":{"type":"STRING","description":"Path relatif API lokal mulai '/', mendukung interpolasi '{{varName}}' dan '{{runId}}'."},"expectedStatus":{"type":"INTEGER","description":"Kode HTTP yang diharapkan (default 200; <=0 berarti 2xx apa saja)."},"headers":{"type":"OBJECT","description":"Header HTTP opsional (mis. Authorization: Bearer {{token}}); Set-Cookie otomatis diteruskan antar-langkah."},"bodyContains":{"type":"STRING"},"jsonBody":{"type":"STRING"},"jsonHasKeys":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar dot-path key JSON yang wajib ada di respons (mis. ['token','user.id'])."},"jsonContains":{"type":"STRING","description":"String JSON berisi pasangan key-value yang wajib cocok pada respons JSON."},"extract":{"type":"OBJECT","description":"Ekstrak nilai dari respons JSON ke variabel untuk langkah berikutnya (mis. {'token':'accessToken','itemId':'data.id'})."}},"required":["path"]},"description":"Daftar smoke-test & chaining endpoint HTTP API lokal VM."},"failOnBrowserErrors":{"type":"BOOLEAN","description":"Default true: gagalkan E2E jika ada console.error, uncaught pageerror, atau HTTP >=400."},"failOnDomIssues":{"type":"BOOLEAN","description":"Default true: gagalkan E2E browser jika ditemukan gambar rusak, overflow horizontal, atau CLS > 0.25."},"stopOnActionError":{"type":"BOOLEAN","description":"Default true: hentikan sisa langkah aksi pada viewport yang sama bila ada langkah yang gagal."}},"required":[]}""",
            ),
            toolDecl(
                "sandbox_env",
                "Kelola environment variables `.env` langsung di Daytona VM (`list` menampilkan key & nilai termasking aman; `set` memperbarui/menambah key; `unset` menghapus key).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["list","set","unset"],"description":"Aksi: 'list' (nilai selalu dimasking), 'set', atau 'unset'."},"vars":{"type":"OBJECT","description":"Objek pasangan key-value string untuk action='set'."},"keys":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar nama variabel untuk action='unset'."},"targetFile":{"type":"STRING","description":"File env tujuan relatif terhadap ~/adam-app (default '.env', mis. 'backend/.env')."}},"required":["action"]}""",
            ),
            toolDecl(
                "sandbox_install_packages",
                "Pasang library/dependency npm atau pip APA SAJA di Daytona VM secara adaptif sesuai kebutuhan nyata proyek — tanpa whitelist kaku & tanpa blacklist (semua paket di ekosistem npm/pip bebas 100%, seperti motion, gsap, lenis, react-aria-components, @base-ui/react, @radix-ui/*, @phosphor-icons/react, recharts, echarts, @tanstack/react-table, three, tiptap, atau paket lain apa pun; jangan memaksakan paket yang tidak perlu) lalu otomatis sinkronkan package.json / requirements.txt dan tree VM ke workspace.",
                """{"type":"OBJECT","properties":{"manager":{"type":"STRING","enum":["npm","pip"]},"packages":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar nama/versi paket npm atau pip APA SAJA yang relevan dengan kebutuhan proyek (maks 25 per panggilan)."},"dev":{"type":"BOOLEAN","description":"Untuk manager='npm', pasang sebagai devDependencies (--save-dev)."},"subdir":{"type":"STRING","description":"Opsional: subfolder relatif proyek (mis. 'frontend' atau 'backend')."}},"required":["manager","packages"]}""",
            ),
        ),
    )
    if (includeGit) {
        add(
            toolDecl(
                "sandbox_git",
                "Operasi Git langsung di repositori Daytona VM (`status`, `diff`, `log`, `branch`, `checkout`, `commit`, `push` dengan token sementara aman tanpa menyimpan token ke .git/config).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["status","diff","log","branch","checkout","commit","push"]},"message":{"type":"STRING","description":"Pesan commit untuk action='commit'."},"branch":{"type":"STRING","description":"Nama branch untuk 'branch' atau 'checkout'."},"create":{"type":"BOOLEAN","description":"Untuk 'checkout' atau 'branch': buat branch baru."},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional: daftar path relatif untuk 'diff' atau 'commit'."},"limit":{"type":"INTEGER","description":"Jumlah entri untuk 'log' (default 10)."}},"required":["action"]}""",
            ),
        )
    }
    if (includeDb) {
        add(
            toolDecl(
                "sandbox_db_inspect",
                "Inspeksi database SQLite di Daytona VM secara READ-ONLY mutlak (`tables`, `schema`, atau `query` SELECT/WITH/PRAGMA table_info/EXPLAIN saja; otomatis mendeteksi *.db/*.sqlite/*.sqlite3).",
                """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["tables","schema","query"]},"dbPath":{"type":"STRING","description":"Opsional: path relatif file SQLite di ~/adam-app (otomatis terdeteksi jika kosong)."},"sql":{"type":"STRING","description":"Kueri SQL read-only (hanya SELECT / WITH ... SELECT / PRAGMA table_info / EXPLAIN) untuk action='query'."}},"required":["action"]}""",
            ),
        )
    }
    if (includeSyncVm) {
        add(
            toolDecl(
                "sandbox_sync_vm",
                "Sinkronisasi dua arah eksplisit antara Daytona VM dan Virtual Workspace (`pull` menarik tree VM + path tertentu yang melampaui batas 500 file; `push` mengirim perubahan lokal ke VM).",
                """{"type":"OBJECT","properties":{"direction":{"type":"STRING","enum":["pull","push"]},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional untuk 'pull': daftar path spesifik di VM untuk ditarik langsung bahkan jika repo >500 file."},"dir":{"type":"STRING","description":"Opsional: filter subfolder saat pull."},"force":{"type":"BOOLEAN","description":"Untuk 'push': paksa sinkronisasi penuh."}},"required":["direction"]}""",
            ),
        )
    }
    if (includeRemotionRender) {
        add(
            toolDecl(
                "sandbox_render_remotion",
                "Render komposisi Remotion (`npx remotion render` atau `npx remotion still`) di Daytona Cloud VM menjadi file video lengkap dengan audio (`.mp4`, `.webm`, `.gif`) atau snapshot frame PNG/JPEG (`renderType='still'`), salin ke `public/renders/`, serta kirim hasilnya langsung ke chat.",
                """{"type":"OBJECT","properties":{"compositionId":{"type":"STRING","description":"ID <Composition> Remotion yang akan dirender (default 'MainVideo')."},"entryPoint":{"type":"STRING","description":"File entry registerRoot Remotion (default 'src/remotion/index.ts')."},"outputFileName":{"type":"STRING","description":"Nama file output di out/ dan public/renders/ (mis. 'reel.mp4' atau 'cover.png')."},"renderType":{"type":"STRING","enum":["video","still"],"description":"'video' (default, render MP4/WebM/GIF dengan trek audio) atau 'still' (render 1 frame gambar PNG/JPEG untuk cover/QA cepat)."},"codec":{"type":"STRING","enum":["h264","vp8","gif","png","jpeg"],"description":"Untuk video: 'h264' (MP4+Audio, default), 'vp8' (WebM), atau 'gif'. Untuk still: 'png' atau 'jpeg'."},"scale":{"type":"NUMBER","description":"Faktor skala resolusi render 0.25-2.0 (mis. 0.67 untuk draft cepat, 1.0 untuk full HD 1080p)."},"muted":{"type":"BOOLEAN","description":"Default false (suara BGM/SFX/Voiceover ikut dirender). Set true hanya jika ingin bisu (--muted)."},"props":{"type":"OBJECT","description":"Opsional: JSON inputProps override yang dikirim ke --props=... saat render."},"frameRange":{"type":"STRING","description":"Opsional: rentang frame 'start-end' (mis. '0-90') untuk video, atau angka frame (mis. '45') untuk still."},"port":{"type":"INTEGER","description":"Port Vite preview untuk menyusun URL unduhan langsung (default 5173)."}},"required":[]}""",
            ),
        )
    }
}

internal fun buildWebResearchDeclarations(): List<JSONObject> = listOf(
    toolDecl(
        "web_research",
        "Riset web live: `action='search'` untuk mencari dokumentasi library/framework atau referensi error melalui Google Search grounding; `action='fetch'` untuk mengekstrak teks bersih dari halaman dokumentasi URL publik (HTTP/HTTPS).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["search","fetch"],"description":"'search' untuk mencari dokumentasi live; 'fetch' untuk membaca isi URL publik."},"query":{"type":"STRING","description":"Wajib jika action='search': kata kunci spesifik (mis. 'tailwindcss v4 vite plugin config')."},"url":{"type":"STRING","description":"Wajib jika action='fetch': URL publik http/https."},"maxChars":{"type":"INTEGER","description":"Untuk action='fetch': batas karakter (500-12000, default 10000)."},"offsetChars":{"type":"INTEGER","description":"Untuk action='fetch': offset karakter paginasi (default 0)."}},"required":["action"]}""",
    ),
)

internal fun buildSubAgentDeclarations(): List<JSONObject> = listOf(
    toolDecl(
        "delegate_subagent",
        "Delegasikan tugas inspeksi, audit keamanan, perencanaan modul, QA verify, atau implementasi modul terisolasi (`worker_implementer` dengan scopePaths—worker dengan scopePaths terpisah otomatis berjalan paralel!) ke sub-agent spesialis di context window terpisah.",
        """{"type":"OBJECT","properties":{"role":{"type":"STRING","enum":["code_explorer","security_auditor","architect_planner","qa_reviewer","worker_implementer"],"description":"Peran spesialis sub-agent. Role read-only: code_explorer, security_auditor, architect_planner, qa_reviewer. Role tulis terisolasi: worker_implementer (WAJIB isi scopePaths)."},"goal":{"type":"STRING","description":"Tujuan spesifik yang harus diaudit/dianalisis/dikerjakan sub-agent."},"scopePaths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar file/folder prioritas (wajib diisi jika role='worker_implementer')."},"maxRounds":{"type":"INTEGER","description":"Batas putaran eksekusi sub-agent (2-8, default 5)."}},"required":["role","goal"]}""",
    ),
)

private fun toolDecl(name: String, desc: String, paramsJson: String): JSONObject {
    return JSONObject()
        .put("name", name)
        .put("description", desc)
        .put("parameters", JSONObject(paramsJson))
}
