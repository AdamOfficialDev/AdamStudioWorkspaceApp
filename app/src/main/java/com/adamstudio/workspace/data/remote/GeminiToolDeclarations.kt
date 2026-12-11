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
    name == "sandbox_check_project" -> a.optString("checkType", "all").ifBlank { "all" }
    name.startsWith("sandbox_") -> a.optString("command").ifBlank { if (name == "sandbox_start_preview") "port ${a.optInt("port", 5173)}" else name }
    name == "workspace_init_project" -> a.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
    name == "code_locate" || name == "workspace_search" -> {
        val q = a.optString("query").ifBlank { a.optString("pattern") }
        "\"${q.take(45)}\""
    }
    name == "code_outline" || name == "workspace_file_outline" ->
        WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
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
    name == "workspace_write_file" || name == "workspace_patch_file" || name == "workspace_delete_file" ->
        WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
    name == "emergent_update_task" -> "${a.optString("taskId")}:${a.optString("status")}"
    else -> a.optString("path").ifBlank { a.optString("title") }.ifBlank { name }
}

internal fun buildCodeIntelDeclarations(): List<JSONObject> = listOf(
    toolDecl(
        "code_locate",
        "Cari lokasi simbol (nama class/fungsi/hook dengan Lstart-Lend), baris kode (+ enclosing symbol & snippet), atau nama file secara cepat di repo GitHub, VM Daytona, workspace, dan lampiran besar.",
        """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fungsi/class/variabel, potongan kode, regex, atau fragmen path file."},"dir":{"type":"STRING","description":"Opsional: filter subfolder seperti src/components"},"kind":{"type":"STRING","enum":["all","symbol","text","file"],"description":"Default 'all'. Gunakan 'symbol' untuk lompat langsung ke definisi fungsi/class."},"isRegex":{"type":"BOOLEAN"},"includeSnippet":{"type":"BOOLEAN"}},"required":["query"]}""",
    ),
    toolDecl(
        "code_outline",
        "Ekstrak peta simbol (class, interface, fun/function, @Composable, hook, heading) beserta rentang baris Lstart-Lend dari file besar tanpa membaca seluruh isi file.",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"query":{"type":"STRING","description":"Opsional: filter nama simbol"}},"required":["path"]}""",
    ),
    toolDecl(
        "code_read_lines",
        "Baca baris tertentu dengan nomor baris (NNN| ) dari file workspace, GitHub, Daytona VM, atau lampiran besar. Selalu gunakan startLine/endLine untuk file ribuan baris.",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}""",
    ),
)

internal fun buildWorkspaceDeclarations(): List<JSONObject> = listOf(
    toolDecl("emergent_ask_clarification", "Tampilkan kartu pertanyaan interaktif + rekomendasi AI.", """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"subtitle":{"type":"STRING"},"recommendation":{"type":"STRING"},"questions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"question":{"type":"STRING"},"type":{"type":"STRING"},"placeholder":{"type":"STRING"},"allowCustomInput":{"type":"BOOLEAN"},"options":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"label":{"type":"STRING"},"description":{"type":"STRING"},"recommended":{"type":"BOOLEAN"}},"required":["id","label"]}}},"required":["id","question","type"]}}},"required":["title","questions"]}"""),
    toolDecl(
        "emergent_set_plan",
        "Tetapkan Blueprint Plan, kontrak arsitektur (filesContract, architectureNotes, designContract, apiContract), dan daftar task di Emergent Plan Card (gunakan mode='merge' saat menambah task lanjutan tanpa mereset tahap yang sudah selesai).",
        """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"summary":{"type":"STRING"},"mode":{"type":"STRING","enum":["merge","replace"]},"stack":{"type":"ARRAY","items":{"type":"STRING"}},"filesContract":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar path file target yang akan dibuat/diubah agar konsisten antar putaran."},"architectureNotes":{"type":"STRING","description":"Kontrak tipe data bersama, struktur state/rute, & struktur modul."},"designContract":{"type":"STRING","description":"Kontrak visual permanen: palet warna hex/token, font pairing, tema terang/gelap, gaya kartu & layout agar konsisten di seluruh putaran."},"apiContract":{"type":"STRING","description":"Kontrak endpoint REST/API, skema request/response JSON, & model data backend-frontend."},"status":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"tasks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"title":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"detail":{"type":"STRING"}},"required":["id","title","status"]}}},"required":["title","summary","tasks"]}""",
    ),
    toolDecl("emergent_update_task", "Update status satu task di Emergent Plan Card.", """{"type":"OBJECT","properties":{"taskId":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"planStatus":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"detail":{"type":"STRING"}},"required":["taskId","status"]}"""),
    toolDecl("workspace_init_project", "Scaffold proyek baru sekaligus dalam 1 langkah (via CLI resmi di Daytona atau template instan). Gunakan ini daripada menulis package.json/vite.config/tsconfig satu per satu.", """{"type":"OBJECT","properties":{"template":{"type":"STRING","enum":["vite-react-ts","vite-vanilla-ts","nextjs-app","node-express-api","static-html"]},"projectTitle":{"type":"STRING"},"extraDependencies":{"type":"ARRAY","items":{"type":"STRING"}},"installDeps":{"type":"BOOLEAN"},"overwrite":{"type":"BOOLEAN"}},"required":["template"]}"""),
    toolDecl("workspace_list_files", "Daftar file di Emergent Virtual Workspace.", """{"type":"OBJECT","properties":{"dir":{"type":"STRING"},"query":{"type":"STRING"}}}"""),
    toolDecl("workspace_file_outline", "Ekstrak daftar simbol & rentang nomor baris (Lstart-Lend) dari file (termasuk file VM & GitHub).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"query":{"type":"STRING"}},"required":["path"]}"""),
    toolDecl("workspace_read_file", "Membaca file dengan nomor baris (mendukung startLine/endLine & otomatis menyertakan outlineMap bila file besar).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
    toolDecl("workspace_read_files", "Membaca hingga 6 file sekaligus (mendukung rentang startLine/endLine per file).", """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}}},"required":["files"]}"""),
    toolDecl("workspace_write_file", "Menulis atau membuat satu file fitur/komponen lengkap tanpa placeholder.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING"}},"required":["path","content"]}"""),
    toolDecl(
        "workspace_write_files",
        "Menulis atau memperbarui hingga 8 file sekaligus dalam 1 putaran untuk menghemat langkah build.",
        """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING"}},"required":["path","content"]}}},"required":["files"]}""",
    ),
    toolDecl(
        "workspace_patch_file",
        "Mengedit satu atau beberapa blok (hunk) pada file yang sudah ada tanpa menulis ulang seluruh file.",
        """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"},"patches":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["replace"]}}},"required":["path"]}""",
    ),
    toolDecl("workspace_delete_file", "Menghapus file dari workspace.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"}},"required":["path"]}"""),
    toolDecl("workspace_verify_project", "Memvalidasi import/export, kelengkapan kode, keamanan secret, anti-monolith, dan menjalankan typecheck/eslint/build (jika Daytona aktif).", """{"type":"OBJECT","properties":{}}"""),
    toolDecl("workspace_search", "Mencari simbol, teks/regex + enclosing symbol & snippet di workspace dan Daytona VM.", """{"type":"OBJECT","properties":{"pattern":{"type":"STRING"},"dir":{"type":"STRING"},"isRegex":{"type":"BOOLEAN"}},"required":["pattern"]}"""),
)

internal fun buildGitHubDeclarations(): List<JSONObject> = listOf(
    toolDecl("github_list_files", "Daftar file di GitHub repo terhubung.", """{"type":"OBJECT","properties":{"prefix":{"type":"STRING"}}}"""),
    toolDecl("github_read_file", "Membaca isi file bernomor baris dari GitHub repo (otomatis outlineMap bila besar).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
    toolDecl("github_search_code", "Mencari kode di GitHub repo terhubung dengan nomor baris & enclosing symbol.", """{"type":"OBJECT","properties":{"query":{"type":"STRING"}},"required":["query"]}"""),
)

internal fun buildDaytonaDeclarations(): List<JSONObject> = listOf(
    toolDecl("sandbox_clone_github", "Clone repository GitHub ke Daytona VM + otomatis membangun indeks simbol & baris.", """{"type":"OBJECT","properties":{"owner":{"type":"STRING"},"repo":{"type":"STRING"},"branch":{"type":"STRING"}}}"""),
    toolDecl("sandbox_run_command", "Jalankan command bash di Daytona Cloud VM.", """{"type":"OBJECT","properties":{"command":{"type":"STRING"}},"required":["command"]}"""),
    toolDecl(
        "sandbox_check_project",
        "Jalankan typecheck (tsc --noEmit), ESLint (bila tersedia), production build (npm run build), atau test suite di Daytona VM lalu kembalikan daftar diagnostik terstruktur (file, line, column, code, message).",
        """{"type":"OBJECT","properties":{"checkType":{"type":"STRING","enum":["all","typecheck","lint","build","test"],"description":"Default 'all' (typecheck + eslint jika ada + build). Gunakan 'lint' untuk ESLint saja atau 'test' untuk npm test."},"command":{"type":"STRING","description":"Opsional: command custom pengganti."}},"required":[]}""",
    ),
    toolDecl("sandbox_start_preview", "Start dev server & preview URL di Daytona VM.", """{"type":"OBJECT","properties":{"port":{"type":"INTEGER"}}}"""),
    toolDecl(
        "sandbox_capture_screenshot",
        "Tangkap screenshot visual asli di Daytona VM (default Desktop 1440x900 & Mobile 390x844) ke WebP ringan plus cek console/pageerror/httpErrors, horizontal overflow, dan peta section halaman (`discoveredSections`). Bisa men-scroll & membidik section/komponen/tab/modal tertentu. Panggil HANYA jika ada pembangunan/perubahan UI web, investigasi bug visual, atau permintaan screenshot/audit tampilan dari user (lewati untuk tugas backend/logika/tanya-jawab non-UI). Hindari memanggil berulang-ulang di setiap langkah kecil: cukup before (1x sebelum ubah UI), audit seperlunya bila ada bug, dan after (1x hasil akhir).",
        """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port server preview di VM (default 5173)."},"route":{"type":"STRING","description":"Path halaman yang akan difoto (default '/')."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop','mobile']. Tambahkan 'tablet' hanya saat mengaudit responsivitas tablet atau diminta user."},"phase":{"type":"STRING","enum":["before","after","check"],"description":"Gunakan 'before' sebelum perbaikan UI, 'after' sesudah perbaikan UI agar user mendapat perbandingan Before-After, atau 'check' untuk audit."},"comparisonGroup":{"type":"STRING","description":"ID grup opsional agar foto before & after berpasangan di UI."},"selector":{"type":"STRING","description":"CSS selector target section/komponen (mis. '#pricing', 'section.hero', '[role=dialog]'). Otomatis di-scroll ke tengah & tunggu animasi sebelum difoto."},"textTarget":{"type":"STRING","description":"Judul/teks section yang ingin dibidik (mis. 'Section A', 'Paket Harga', 'Testimoni'). Playwright otomatis mencari container section-nya dan men-scroll ke sana."},"scrollPercent":{"type":"INTEGER","description":"Alternatif scroll vertikal 0-100 persen bila ingin membidik area tengah/bawah halaman tanpa selector."},"captureScope":{"type":"STRING","enum":["auto","viewport","element","fullpage"],"description":"Default 'auto' (otomatis fokus ke target atau crop container bila lebih tinggi dari layar; 'element' = crop khusus elemen target; 'fullpage' = seluruh panjang halaman)."},"actions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","hover","fill","scroll_to","wait"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING"},"ms":{"type":"INTEGER"}}},"description":"Aksi interaksi pra-foto (mis. klik tab/tombol/modal sebelum screenshot diambil)."},"fullPage":{"type":"BOOLEAN","description":"Alias untuk captureScope='fullpage' (default false agar detail section tetap tajam)."},"reason":{"type":"STRING"}},"required":[]}""",
    ),
)

private fun toolDecl(name: String, desc: String, paramsJson: String): JSONObject {
    return JSONObject()
        .put("name", name)
        .put("description", desc)
        .put("parameters", JSONObject(paramsJson))
}
