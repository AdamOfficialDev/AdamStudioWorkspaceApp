package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import org.json.JSONArray

/**
 * Single source of truth registry for all 53 canonical Gemini Live J.A.R.V.I.S. device-control,
 * sensory, and sub-agent tools plus backward-compatible aliases (`get_screen_elements` -> `observe_screen`).
 *
 * `GeminiLiveProtocol.buildDeviceControlToolsJson()` and `GeminiLiveInteractionsProtocol`
 * read directly from this registry so tool schemas and runtime dispatch can never drift apart.
 */
object LiveToolRegistry {

    val DESCRIPTORS: List<LiveToolDescriptor> = listOf(
        LiveToolDescriptor(
            name = "observe_screen",
            kind = LiveToolKind.OBSERVE,
            aliases = setOf("get_screen_elements"),
            description = "WAJIB dibaca sebelum mengetuk/mengetik/menggulir layar. Memindai seluruh jendela aktif (aplikasi, dialog, popup, keyboard) dalam koordinat fisik per-piksel (px, py, pixelBounds, screenWidthPx x screenHeightPx, orientation portrait/landscape, rotationDegrees) sekaligus 0–1000 (real_display_0_1000), beserta scrollContainers (scrollAxis: vertical/horizontal/both).",
            params = listOf(
                LiveToolParamSpec("max_elements", "INTEGER", "Maksimal jumlah elemen (10–160, default 90)."),
            ),
        ),
        LiveToolDescriptor(
            name = "tap_node",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "Mengetuk elemen secara presisi di titik tengah piksel aslinya memakai nomor index dari observe_screen atau screenAfter terakhir. Langsung eksekusi tanpa konfirmasi. Dilarang untuk membuka/pindah aplikasi (pakai open_app).",
            params = listOf(
                LiveToolParamSpec("index", "INTEGER", "Nomor index elemen dari snapshot layar terakhir.", required = true),
                LiveToolParamSpec("scope", "STRING", "Opsional: 'auto' (default Content-First: otomatis memilih 'content' saat di browser), 'content' (isi web/WebView), 'chrome' (toolbar/setting/tab browser), 'overlay' (dialog/menu popup), atau 'any'."),
            ),
        ),
        LiveToolDescriptor(
            name = "tap_element",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "Mengetuk tombol/elemen dengan pencocokan cerdas dwibahasa terhadap teks, contentDescription, hint, dan viewId. Saat browser menampilkan halaman web, default otomatis mengarah ke isi website (scope='content'), BUKAN toolbar browser (set scope='chrome' hanya jika pengguna eksplisit meminta kontrol/setting/tab browser).",
            params = listOf(
                LiveToolParamSpec("text", "STRING", "Label, deskripsi, atau kata kunci elemen (ID/EN).", required = true),
                LiveToolParamSpec("scope", "STRING", "Opsional: 'auto' (default Content-First), 'content' (isi web), 'chrome' (toolbar browser), 'overlay' (popup/dialog), atau 'any'."),
            ),
        ),
        LiveToolDescriptor(
            name = "tap_screen",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "DILARANG dipakai untuk tombol/menu/baris yang ada di observe_screen atau screenAfter (selalu gunakan tap_node(index) atau tap_element(text) agar titik tengah piksel 100% tepat!). Gunakan tap_screen HANYA sebagai pilihan terakhir untuk area kanvas/visual murni tanpa node Aksesibilitas — mendukung koordinat per-piksel asli (px/py atau coord_space='pixel'/'frame_pixel') maupun 0–1000 (x/y). Otomatis dilindungi Content-First scope saat di browser.",
            params = listOf(
                LiveToolParamSpec("x", "NUMBER", "Koordinat X kiri-ke-kanan (0–1000 bila normalized, atau piksel jika coord_space='pixel'/'frame_pixel')."),
                LiveToolParamSpec("y", "NUMBER", "Koordinat Y atas-ke-bawah (0–1000 bila normalized, atau piksel jika coord_space='pixel'/'frame_pixel')."),
                LiveToolParamSpec("px", "NUMBER", "Opsional: koordinat X per-piksel fisik persis (mengikuti orientasi portrait/landscape aktif)."),
                LiveToolParamSpec("py", "NUMBER", "Opsional: koordinat Y per-piksel fisik persis (mengikuti orientasi portrait/landscape aktif)."),
                LiveToolParamSpec("coord_space", "STRING", "Opsional: 'pixel' (piksel layar fisik), 'frame_pixel' (piksel frame gambar), atau 'normalized' (0–1000)."),
                LiveToolParamSpec("scope", "STRING", "Opsional: 'auto' (default Content-First), 'content' (isi web), 'chrome' (toolbar browser), 'overlay' (popup/dialog), atau 'any'."),
                LiveToolParamSpec("snap_to_node", "BOOLEAN", "Opsional: true (default) untuk snap ke tombol Aksesibilitas terdekat; set false untuk ketukan presisi mentah pada kanvas/grid/custom view."),
            ),
        ),
        LiveToolDescriptor(
            name = "long_press",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 200L,
            description = "Menekan dan menahan elemen atau koordinat layar (menu konteks, seleksi pesan, atau icon). Berikan salah satu: index, text, px+py, atau x+y.",
            params = listOf(
                LiveToolParamSpec("index", "INTEGER", "Nomor index elemen dari observe_screen."),
                LiveToolParamSpec("text", "STRING", "Label/teks elemen yang ditahan."),
                LiveToolParamSpec("x", "NUMBER", "Koordinat X (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("y", "NUMBER", "Koordinat Y (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("px", "NUMBER", "Opsional: koordinat X per-piksel fisik persis."),
                LiveToolParamSpec("py", "NUMBER", "Opsional: koordinat Y per-piksel fisik persis."),
                LiveToolParamSpec("coord_space", "STRING", "Opsional: 'pixel', 'frame_pixel', atau 'normalized'."),
                LiveToolParamSpec("duration_ms", "INTEGER", "Durasi tahan dalam ms (450–2000, default 700)."),
            ),
        ),
        LiveToolDescriptor(
            name = "double_tap",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "Mengetuk dua kali koordinat layar terkalibrasi (misalnya like video atau zoom), mendukung px/py per-piksel maupun x/y 0–1000.",
            params = listOf(
                LiveToolParamSpec("x", "NUMBER", "Koordinat X (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("y", "NUMBER", "Koordinat Y (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("px", "NUMBER", "Opsional: koordinat X per-piksel fisik persis."),
                LiveToolParamSpec("py", "NUMBER", "Opsional: koordinat Y per-piksel fisik persis."),
                LiveToolParamSpec("coord_space", "STRING", "Opsional: 'pixel', 'frame_pixel', atau 'normalized'."),
            ),
        ),
        LiveToolDescriptor(
            name = "swipe_scroll",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 240L,
            description = "Menggulir atau menggeser layar secara adaptif sesuai struktur container aktif: daftar biasa digeser halus dengan jeda tahan agar tidak overshoot; feed/pager vertikal layar penuh otomatis memakai swipe cepat tanpa tahan (zero end-hold) dan jarak cukup agar benar-benar berpindah ke item/video berikutnya. Sesuaikan direction dengan scrollAxis ('horizontal' -> left/right; 'vertical' -> up/down).",
            params = listOf(
                LiveToolParamSpec("direction", "STRING", "Salah satu: down, up, left, right.", required = true),
                LiveToolParamSpec("amount", "STRING", "Jarak scroll: small (presisi/opsi dekat), medium (default adaptif), atau large (geser lebih jauh/pindah item pager)."),
            ),
        ),
        LiveToolDescriptor(
            name = "drag_swipe",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 240L,
            description = "Menggeser jari presisi dari titik awal ke titik akhir untuk slider, wheel/roller picker jam & menit, drawer, atau carousel — mendukung koordinat per-piksel (start_px/start_py/end_px/end_py atau coord_space='pixel'/'frame_pixel') serta 0–1000.",
            params = listOf(
                LiveToolParamSpec("start_x", "NUMBER", "X awal (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("start_y", "NUMBER", "Y awal (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("end_x", "NUMBER", "X akhir (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("end_y", "NUMBER", "Y akhir (0–1000 atau piksel sesuai coord_space)."),
                LiveToolParamSpec("start_px", "NUMBER", "Opsional: X awal per-piksel fisik persis."),
                LiveToolParamSpec("start_py", "NUMBER", "Opsional: Y awal per-piksel fisik persis."),
                LiveToolParamSpec("end_px", "NUMBER", "Opsional: X akhir per-piksel fisik persis."),
                LiveToolParamSpec("end_py", "NUMBER", "Opsional: Y akhir per-piksel fisik persis."),
                LiveToolParamSpec("coord_space", "STRING", "Opsional: 'pixel', 'frame_pixel', atau 'normalized'."),
                LiveToolParamSpec("duration_ms", "INTEGER", "Durasi geser ms (120–1500, default 350)."),
            ),
        ),
        LiveToolDescriptor(
            name = "execute_action_batch",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 220L,
            description = "Menjalankan rangkaian aksi berurutan dalam satu panggilan (tap, double_tap, long_press, drag, wait) untuk interaksi berulang, pengisian grid/puzzle, atau urutan koordinat presisi (maks 80 aksi per batch). Default snap_to_node=false agar akurat pada custom view/board. Otomatis berhenti aman jika layar sensitif muncul, pengguna berpindah aplikasi, atau orientasi berubah.",
            params = listOf(
                LiveToolParamSpec("actions_json", "STRING", "JSON array aksi, contoh: [{\"type\":\"tap\",\"x\":200,\"y\":350},{\"type\":\"wait\",\"ms\":120},{\"type\":\"drag\",\"start_x\":200,\"start_y\":400,\"end_x\":600,\"end_y\":400}].", required = true),
                LiveToolParamSpec("coord_space", "STRING", "Opsional: coord_space default untuk semua item ('normalized' 0–1000, 'pixel', atau 'frame_pixel')."),
                LiveToolParamSpec("default_delay_ms", "INTEGER", "Jeda default antar aksi dalam ms (0–2000, default 90)."),
                LiveToolParamSpec("snap_to_node", "BOOLEAN", "Opsional: default false agar tiap tap di batch mengenai koordinat persis tanpa snap ke tombol terdekat."),
            ),
        ),
        LiveToolDescriptor(
            name = "draw_strokes",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 220L,
            description = "Menggambar satu atau lebih garis/kurva multi-titik (polyline/Bezier) secara mulus pada area kanvas/gambar/tulis tangan tanpa snap ke node. Mendukung target_region agar koordinat stroke 0–1000 terkunci di dalam batas kanvas (tidak keluar ke toolbar) serta chunking otomatis aman OS dan pembatalan jika layar sensitif/pindah aplikasi/orientasi berubah.",
            params = listOf(
                LiveToolParamSpec("strokes_json", "STRING", "JSON array stroke: tiap stroke berupa array titik [[x,y],[x,y],...] atau objek {\"points\":[[x,y],...],\"duration_ms\":450}. Maks 48 stroke, 256 titik/stroke.", required = true),
                LiveToolParamSpec("target_region_json", "STRING", "Opsional: JSON bounding box area kanvas {\"left\":100,\"top\":200,\"right\":900,\"bottom\":800,\"coord_space\":\"normalized\"} agar seluruh stroke dipetakan dan dikunci aman di dalam kanvas."),
                LiveToolParamSpec("coord_space", "STRING", "Opsional: 'normalized' (default 0–1000), 'pixel', atau 'frame_pixel' (diabaikan saat target_region_json dipakai karena titik relatif 0–1000 ke region)."),
                LiveToolParamSpec("stroke_duration_ms", "INTEGER", "Durasi default per stroke dalam ms (60–10000, default 450)."),
                LiveToolParamSpec("pause_between_strokes_ms", "INTEGER", "Jeda antar stroke dalam ms (0–1500, default 80)."),
                LiveToolParamSpec("smooth", "BOOLEAN", "Opsional: true (default) untuk kurva kuadratik halus; false untuk sudut tajam/geometris."),
            ),
        ),
        LiveToolDescriptor(
            name = "type_text",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "Mengetik teks ke kolom input aktif atau target_index dari observe_screen. Untuk pencarian baru atau mengganti isi lama, selalu set clear_existing=true agar placeholder/teks lama tidak ikut terbawa. Otomatis fallback ke clipboard paste jika setText ditolak.",
            params = listOf(
                LiveToolParamSpec("text", "STRING", "Teks yang ingin diketik.", required = true),
                LiveToolParamSpec("target_index", "INTEGER", "Opsional: index kolom input dari observe_screen."),
                LiveToolParamSpec("clear_existing", "BOOLEAN", "Hapus isi lama terlebih dahulu (disarankan true untuk kolom pencarian/input baru)."),
                LiveToolParamSpec("press_enter", "BOOLEAN", "Tekan Enter/Search setelah mengetik."),
            ),
        ),
        LiveToolDescriptor(
            name = "press_key",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "Menekan tombol keyboard/editing: enter, search, go, done, send, backspace, dismiss_keyboard, copy, paste, cut, atau select_all.",
            params = listOf(
                LiveToolParamSpec("key", "STRING", "Nama tombol.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "global_action",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 260L,
            description = "Menjalankan aksi sistem Android asli: back (WAJIB TEPAT 1X per perintah pengguna kecuali pengguna eksplisit menyebut angka seperti 'dua kali'/'2x' — DILARANG spam back!), home, recents, close_app (menutup aplikasi aktif via Recents swipe-dismiss, BUKAN sekadar tombol home), clear_recents (menutup semua aplikasi di Recents / Hapus semua), notifications, quick_settings, split_screen, power_dialog, lock_screen, atau take_screenshot.",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "Nama aksi sistem (termasuk close_app dan clear_recents).", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "wait_ms",
            kind = LiveToolKind.WAIT,
            description = "Menunggu singkat (100–3000 ms) saat layar sedang memuat atau animasi berjalan. JANGAN dipakai untuk menunggu iklan/tombol Skip Ad/popup (pakai watch_screen_rule(rule_type='auto_skip_ads', one_shot=false) agar pemantauan tidak berhenti).",
            params = listOf(
                LiveToolParamSpec("ms", "INTEGER", "Durasi tunggu dalam milidetik."),
            ),
        ),
        LiveToolDescriptor(
            name = "open_app",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 450L,
            description = "Gunakan saat pengguna HANYA meminta membuka atau pindah ke aplikasi lain (WhatsApp/WA, Instagram/IG, TikTok/TT, YouTube/YT, Chrome, Kamera, dll.). Jika pengguna meminta membuka aplikasi LALU melakukan aksi di dalamnya (buat/set alarm, isi form, pilih menu, dll.), JANGAN berhenti di open_app — panggil delegate_ui_mission(goal=..., start_app=..., max_steps=16). JANGAN dipakai untuk 'buka setting/pengaturan' saat pengguna sedang di dalam aplikasi pihak ketiga (itu pengaturan in-app — gunakan observe_screen / tap_node / tap_element), kecuali eksplisit Pengaturan HP/Android (set is_system_explicit=true).",
            params = listOf(
                LiveToolParamSpec("app_name", "STRING", "Nama aplikasi, singkatan umum (WA/IG/YT/TT), atau package name.", required = true),
                LiveToolParamSpec("is_system_explicit", "BOOLEAN", "Set true HANYA jika pengguna secara eksplisit meminta membuka aplikasi Pengaturan HP/Android saat aplikasi lain sedang aktif."),
            ),
        ),
        LiveToolDescriptor(
            name = "list_apps",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Mencari daftar aplikasi terinstal yang bisa dibuka pada HP pengguna.",
            params = listOf(
                LiveToolParamSpec("query", "STRING", "Kata kunci opsional untuk menyaring nama aplikasi."),
            ),
        ),
        LiveToolDescriptor(
            name = "open_url",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 450L,
            description = "Membuka tautan http/https di browser atau aplikasi terkait. Opsional: isi browser='current' agar terbuka di browser aktif, atau nama browser tertentu.",
            params = listOf(
                LiveToolParamSpec("url", "STRING", "URL lengkap dengan http:// atau https://.", required = true),
                LiveToolParamSpec("browser", "STRING", "Opsional: nama browser target atau 'current' untuk memakai browser yang sedang terbuka."),
            ),
        ),
        LiveToolDescriptor(
            name = "open_settings",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 450L,
            description = "HANYA untuk Pengaturan SISTEM Android HP (wifi, bluetooth, display, sound, battery, apps, app_info, notifications, notification_access, dnd, write_settings, security, privacy, language, keyboard, developer, accessibility, location, airplane, date, storage, network, atau main). Pakai page='notification_access' untuk membuka izin Akses Notifikasi (bukan 'notifications'). Jika pengguna meminta mengubah pengaturan setelah halaman dibuka, WAJIB lanjutkan dengan delegate_ui_mission. JANGAN dipakai saat pengguna sedang di dalam TikTok/WhatsApp/IG/YT dan bilang 'buka setting' untuk akun/aplikasi itu (pakai observe_screen / tap_node / tap_element).",
            params = listOf(
                LiveToolParamSpec("page", "STRING", "Nama halaman pengaturan sistem Android (misal wifi, display, app_info, notifications, notification_access, dnd, write_settings, accessibility)."),
                LiveToolParamSpec("package_name", "STRING", "Opsional: package aplikasi target khusus untuk page='app_info' atau 'write_settings' (kosong = app aktif/aplikasi ini)."),
                LiveToolParamSpec("is_system_explicit", "BOOLEAN", "Set true HANYA jika pengguna secara eksplisit meminta Pengaturan HP/Android (bukan settings dalam aplikasi aktif)."),
            ),
        ),
        LiveToolDescriptor(
            name = "share_text",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Membuka lembar berbagi (Share Sheet) Android untuk mengirim teks ke aplikasi lain.",
            params = listOf(
                LiveToolParamSpec("text", "STRING", "Teks yang ingin dibagikan.", required = true),
                LiveToolParamSpec("title", "STRING", "Judul chooser opsional."),
            ),
        ),
        LiveToolDescriptor(
            name = "dial_number",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Membuka aplikasi telepon dengan nomor sudah terisi (ACTION_DIAL).",
            params = listOf(
                LiveToolParamSpec("phone_number", "STRING", "Nomor telepon (angka, opsional diawali +).", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "set_alarm",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Membuat alarm HANYA di aplikasi Jam bawaan Android (via intent sistem). JANGAN dipakai jika pengguna meminta aplikasi alarm pihak ketiga/Play Store tertentu atau sedang berada di dalam aplikasi alarm pihak ketiga — gunakan delegate_ui_mission(goal=..., start_app=..., max_steps=16) dengan jam & menit persis.",
            params = listOf(
                LiveToolParamSpec("hour", "INTEGER", "Jam (0–23).", required = true),
                LiveToolParamSpec("minute", "INTEGER", "Menit (0–59).", required = true),
                LiveToolParamSpec("label", "STRING", "Label alarm opsional."),
            ),
        ),
        LiveToolDescriptor(
            name = "set_timer",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Memasang timer hitung mundur HANYA di aplikasi Jam bawaan Android (via intent sistem). Untuk aplikasi timer pihak ketiga tertentu, gunakan delegate_ui_mission.",
            params = listOf(
                LiveToolParamSpec("seconds", "INTEGER", "Durasi timer dalam detik (1–86400).", required = true),
                LiveToolParamSpec("label", "STRING", "Label timer opsional."),
            ),
        ),
        LiveToolDescriptor(
            name = "get_device_state",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Membaca status perangkat real-time: baterai, pengisian daya, koneksi jaringan, volume media/ring/alarm, mode dering, kecerahan layar, status keyboard, dan Aksesibilitas.",
        ),
        LiveToolDescriptor(
            name = "media_control",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Mengontrol pemutar musik/video aktif: play_pause, play, pause, next, previous, atau stop.",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "Perintah media.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "adjust_volume",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Mengatur volume HP (stream: media, ring, alarm, call; action: up, down, mute, unmute, set).",
            params = listOf(
                LiveToolParamSpec("stream", "STRING", "Jenis volume: media, ring, alarm, atau call."),
                LiveToolParamSpec("action", "STRING", "up, down, mute, unmute, atau set.", required = true),
                LiveToolParamSpec("percent", "INTEGER", "Target persen 0–100 (khusus action=set)."),
            ),
        ),
        LiveToolDescriptor(
            name = "set_flashlight",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Menyalakan atau mematikan lampu senter belakang HP.",
            params = listOf(
                LiveToolParamSpec("enabled", "BOOLEAN", "true untuk menyalakan, false untuk mematikan.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "clipboard_action",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Membaca, menulis, atau menghapus teks di clipboard HP (action: read, write, clear).",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "read, write, atau clear.", required = true),
                LiveToolParamSpec("text", "STRING", "Teks untuk ditulis (khusus action=write)."),
            ),
        ),
        LiveToolDescriptor(
            name = "scroll_until_found",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 200L,
            description = "Menggulir layar secara halus & bertahap sesuai sumbu container (vertical up/down atau horizontal left/right) sambil memindai elemen di setiap langkah, lalu BERHENTI SEGERA begitu target (misal jam '10:00' atau nama opsi) ditemukan di layar tanpa melewati/overshoot.",
            params = listOf(
                LiveToolParamSpec("query", "STRING", "Teks atau kata kunci yang dicari di layar/komentar.", required = true),
                LiveToolParamSpec("direction", "STRING", "Arah gulir sesuai sumbu container: down (default), up, left, atau right."),
                LiveToolParamSpec("amount", "STRING", "Jarak gulir halus per langkah: small, medium (default), atau large."),
                LiveToolParamSpec("max_scrolls", "INTEGER", "Maksimal jumlah guliran (1–30, default 12)."),
                LiveToolParamSpec("tap_if_found", "BOOLEAN", "Jika true, langsung ketuk elemen tersebut setelah ditemukan (default false)."),
            ),
        ),
        LiveToolDescriptor(
            name = "wait_and_tap",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 180L,
            description = "Menunggu hingga elemen target (misalnya tombol tutup popup atau hasil loading) benar-benar muncul dan aktif, lalu langsung mengetuknya. Untuk permintaan skip iklan yang mungkin berlangsung lama atau berulang, utamakan watch_screen_rule(rule_type='auto_skip_ads', one_shot=false).",
            params = listOf(
                LiveToolParamSpec("query", "STRING", "Label atau kata kunci elemen yang ditunggu (misal 'skip ad', 'lewati iklan', 'tutup').", required = true),
                LiveToolParamSpec("timeout_ms", "INTEGER", "Batas waktu tunggu dalam milidetik (500–15000, default 6000)."),
                LiveToolParamSpec("poll_interval_ms", "INTEGER", "Interval pindai dalam milidetik (250–1500, default 450)."),
            ),
        ),
        LiveToolDescriptor(
            name = "watch_screen_rule",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Memasang pemantau layar proaktif di latar belakang agar agen bertindak otomatis tanpa menunggu perintah ulang. Gunakan rule_type='auto_skip_ads' saat pengguna bilang 'kalau ada iklan lewati/skip otomatis', 'tap_on_appear' untuk mengetuk elemen saat muncul, atau 'notify_on_appear' untuk memberi tahu saat teks muncul.",
            params = listOf(
                LiveToolParamSpec("rule_type", "STRING", "Jenis aturan: auto_skip_ads, tap_on_appear, atau notify_on_appear.", required = true),
                LiveToolParamSpec("query", "STRING", "Kata kunci elemen target (wajib untuk tap_on_appear dan notify_on_appear)."),
                LiveToolParamSpec("target_package", "STRING", "Filter opsional package aplikasi (misal 'youtube' atau 'tiktok')."),
                LiveToolParamSpec("one_shot", "BOOLEAN", "true untuk aktif sekali lalu hapus; false untuk pantau terus-menerus (default false pada auto_skip_ads)."),
            ),
        ),
        LiveToolDescriptor(
            name = "list_watch_rules",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Melihat daftar aturan pemantau layar proaktif (watch_screen_rule) yang sedang aktif beserta jumlah pemicuannya.",
        ),
        LiveToolDescriptor(
            name = "clear_watch_rules",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Menghapus aturan pemantau layar proaktif tertentu (via rule_id) atau menghentikan seluruh aturan yang aktif jika rule_id dikosongkan.",
            params = listOf(
                LiveToolParamSpec("rule_id", "STRING", "ID aturan opsional untuk dihapus; kosongkan untuk menghapus semua aturan aktif."),
            ),
        ),
        // --- 6 Hardware & Screen Intelligence Tools ---
        LiveToolDescriptor(
            name = "set_ringer_mode",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Mengatur mode dering/suara HP: normal, vibrate (getar), silent (senyap), atau dnd (Jangan Ganggu).",
            params = listOf(
                LiveToolParamSpec("mode", "STRING", "Salah satu: normal, vibrate, silent, dnd.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "set_brightness",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Mengatur tingkat kecerahan layar (5–100%) atau mode otomatis (auto=true/false).",
            params = listOf(
                LiveToolParamSpec("percent", "INTEGER", "Tingkat kecerahan 5–100."),
                LiveToolParamSpec("auto", "BOOLEAN", "true untuk kecerahan otomatis, false untuk manual."),
            ),
        ),
        LiveToolDescriptor(
            name = "vibrate_pattern",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Memberikan umpan balik getar haptik di HP (pattern: short, double, alert, atau sos).",
            params = listOf(
                LiveToolParamSpec("pattern", "STRING", "Pola getar: short, double, alert, atau sos.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "open_quick_panel",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 360L,
            description = "Membuka panel cepat mengambang Android (Settings Panel): wifi, internet, volume, atau nfc.",
            params = listOf(
                LiveToolParamSpec("panel", "STRING", "Panel cepat: wifi, internet, volume, atau nfc.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "extract_screen_digest",
            kind = LiveToolKind.OBSERVE,
            description = "Mengekstrak ringkasan teks bersih seluruh layar aktif (artikel, chat, berita, komentar, error) tanpa koordinat penuh sehingga hemat token.",
            params = listOf(
                LiveToolParamSpec("max_items", "INTEGER", "Maksimal item teks (10–120, default 50)."),
            ),
        ),
        LiveToolDescriptor(
            name = "search_in_app",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 220L,
            description = "Alur otomatis satu langkah untuk menemukan kotak pencarian (Search), mengetik kata kunci bersih, dan menekan Cari/Enter. Di dalam browser yang sedang menampilkan halaman web (hasWebContent=true / activePageHost terisi), mode 'auto' & 'in_page' otomatis menarget kolom pencarian DI DALAM WEBSITE (bukan URL bar/omnibox). Gunakan scope='browser_url' hanya jika pengguna meminta membuka URL/mencari dari address bar browser.",
            params = listOf(
                LiveToolParamSpec("app_name", "STRING", "Opsional: nama aplikasi yang dibuka dulu sebelum mencari (kosong = cari di layar aktif)."),
                LiveToolParamSpec("query", "STRING", "Kata kunci yang ingin dicari.", required = true),
                LiveToolParamSpec("submit", "BOOLEAN", "Tekan Enter/Search otomatis setelah mengetik (default true)."),
                LiveToolParamSpec("scope", "STRING", "Opsional: 'auto' (default, otomatis in-page saat di halaman web), 'in_page' (wajib kolom cari dalam halaman web), atau 'browser_url' (address bar/omnibox browser)."),
            ),
        ),
        // --- 9 Personal Senses (Notifications, Contacts, Calendar, Location/Maps, Camera) ---
        LiveToolDescriptor(
            name = "get_notifications",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Membaca notifikasi aktif di bilah status HP {{USER_NAME}} (WhatsApp, Telegram, Gmail, dll.) beserta kunci untuk membalas/menutup.",
            params = listOf(
                LiveToolParamSpec("package_filter", "STRING", "Opsional: filter nama aplikasi/package (misal 'whatsapp', 'telegram')."),
                LiveToolParamSpec("limit", "INTEGER", "Maksimal jumlah notifikasi (1–50, default 20)."),
            ),
        ),
        LiveToolDescriptor(
            name = "reply_notification",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Membalas cepat pesan langsung dari notifikasi (RemoteInput, misalnya balas chat WhatsApp tanpa keluar aplikasi). Membutuhkan konfirmasi jika guard sensitif aktif.",
            params = listOf(
                LiveToolParamSpec("notification_key", "STRING", "Key unik notifikasi dari get_notifications.", required = true),
                LiveToolParamSpec("message", "STRING", "Teks balasan yang ingin dikirim.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "dismiss_notification",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Menghapus satu notifikasi berdasarkan notification_key atau menghapus semua notifikasi non-permanen dengan 'all'.",
            params = listOf(
                LiveToolParamSpec("notification_key", "STRING", "Key notifikasi atau 'all'.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "find_contact",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Mencari nomor telepon dan email di daftar Kontak HP {{USER_NAME}} berdasarkan nama.",
            params = listOf(
                LiveToolParamSpec("query", "STRING", "Nama kontak yang dicari.", required = true),
                LiveToolParamSpec("limit", "INTEGER", "Maksimal jumlah hasil (1–25, default 10)."),
            ),
        ),
        LiveToolDescriptor(
            name = "get_upcoming_events",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Membaca agenda & jadwal kalender {{USER_NAME}} untuk beberapa hari ke depan.",
            params = listOf(
                LiveToolParamSpec("days_ahead", "INTEGER", "Rentang hari ke depan (1–60, default 7)."),
                LiveToolParamSpec("limit", "INTEGER", "Maksimal agenda (1–30, default 12)."),
            ),
        ),
        LiveToolDescriptor(
            name = "create_calendar_event",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Membuka form buat jadwal/acara Kalender Android dengan judul, waktu, lokasi, dan catatan sudah terisi (zero-permission).",
            params = listOf(
                LiveToolParamSpec("title", "STRING", "Judul acara/jadwal.", required = true),
                LiveToolParamSpec("start_offset_minutes", "INTEGER", "Mulai berapa menit dari sekarang (default 60)."),
                LiveToolParamSpec("duration_minutes", "INTEGER", "Durasi acara dalam menit (default 60)."),
                LiveToolParamSpec("location", "STRING", "Lokasi acara opsional."),
                LiveToolParamSpec("description", "STRING", "Catatan/deskripsi acara opsional."),
            ),
        ),
        LiveToolDescriptor(
            name = "get_current_location",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Membaca lokasi GPS/jaringan perangkat saat ini (koordinat & alamat terdekat saat sesi Live aktif).",
        ),
        LiveToolDescriptor(
            name = "navigate_maps",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 450L,
            description = "Memulai navigasi Google Maps langsung ke tujuan (driving, walking, bicycling, atau two_wheeler/motor).",
            params = listOf(
                LiveToolParamSpec("destination", "STRING", "Alamat atau nama tempat tujuan.", required = true),
                LiveToolParamSpec("mode", "STRING", "Mode perjalanan: driving (default), walking, bicycling, two_wheeler."),
            ),
        ),
        LiveToolDescriptor(
            name = "capture_camera_look",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Menggunakan mata kamera fisik (front/back) untuk memotret sekitar HP sekali jalan lalu menganalisis objek/dokumen/teks di depan kamera.",
            params = listOf(
                LiveToolParamSpec("lens", "STRING", "Kamera yang dipakai: back (default) atau front."),
                LiveToolParamSpec("prompt", "STRING", "Pertanyaan spesifik tentang apa yang ingin dilihat/dibaca dari kamera."),
            ),
        ),
        // --- 5 J.A.R.V.I.S. Sub-Agents ---
        LiveToolDescriptor(
            name = "delegate_ui_mission",
            kind = LiveToolKind.UI_MUTATION,
            description = "OTAK UTAMA KONTROL MULTI-LANGKAH ANDROID (Vision + Accessibility closed-loop): membaca gambar layar real-time terbaru DAN pohon elemen (termasuk status Switch/CheckBox checked=true/false) di setiap langkah, menggulir halus seperti manusia, otomatis mencoba ulang bila ada kendala sementara dan terus berlanjut hingga goal selesai, serta MEMVERIFIKASI tujuan akhir benar-benar tercapai di layar sebelum selesai (ok=true hanya jika completed=true). WAJIB dipakai untuk semua perintah majemuk atau kontrol aplikasi/Settings apa pun.",
            params = listOf(
                LiveToolParamSpec("goal", "STRING", "Tujuan LENGKAP misi UI beserta semua angka/jam/AM-PM/nama/status ON-OFF/teks PERSIS sesuai permintaan pengguna.", required = true),
                LiveToolParamSpec("max_steps", "INTEGER", "Batas langkah awal (1–32, default 16; otomatis diperpanjang selama ada progres nyata).", required = false),
                LiveToolParamSpec("start_app", "STRING", "Opsional: nama aplikasi awal yang langsung dibuka sebelum langkah 1.", required = false),
            ),
        ),
        LiveToolDescriptor(
            name = "delegate_web_research",
            kind = LiveToolKind.SYSTEM_QUERY,
            description = "Sub-Agent Research Intel: mencari informasi real-time di internet via Google Search grounding atau membaca isi bersih halaman web publik (http/https).",
            params = listOf(
                LiveToolParamSpec("query_or_url", "STRING", "Pertanyaan riset/pencarian atau URL publik http/https.", required = true),
                LiveToolParamSpec("action", "STRING", "Opsional: 'search' (default untuk query) atau 'fetch' (untuk membaca URL)."),
                LiveToolParamSpec("max_chars", "INTEGER", "Maksimal karakter bacaan untuk mode fetch (500–12000, default 6000)."),
                LiveToolParamSpec("offset_chars", "INTEGER", "Offset karakter bacaan untuk mode fetch (default 0)."),
            ),
        ),
        LiveToolDescriptor(
            name = "delegate_workspace_task",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Sub-Agent Workspace Architect: menjembatani suara Live dengan workspace {{APP_NAME}} (status, list_projects, open_project, inspect_files, read_file, search_code, create_project, send_task, create_checkpoint, list_checkpoints) tanpa mengganggu sesi lain.",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "Aksi: status, list_projects, open_project, inspect_files, read_file, search_code, create_project, send_task, create_checkpoint, atau list_checkpoints.", required = true),
                LiveToolParamSpec("project_query", "STRING", "ID, judul, atau kata kunci nama proyek target (kosong = proyek aktif)."),
                LiveToolParamSpec("query", "STRING", "Kata kunci untuk list_projects atau search_code."),
                LiveToolParamSpec("title", "STRING", "Judul proyek baru (untuk create_project)."),
                LiveToolParamSpec("builder_mode", "STRING", "Mode proyek baru: EMERGENT (default), REANIMATE, atau CHAT."),
                LiveToolParamSpec("prompt", "STRING", "Instruksi/tugas coding atau steering yang dikirim ke proyek."),
                LiveToolParamSpec("file_path", "STRING", "Path file workspace (untuk read_file)."),
                LiveToolParamSpec("start_line", "INTEGER", "Baris awal baca file (opsional)."),
                LiveToolParamSpec("end_line", "INTEGER", "Baris akhir baca file (opsional)."),
                LiveToolParamSpec("prefix", "STRING", "Filter awalan path (untuk inspect_files)."),
                LiveToolParamSpec("label", "STRING", "Pesan snapshot Git lokal (untuk create_checkpoint)."),
                LiveToolParamSpec("auto_start", "BOOLEAN", "Jika true pada create_project dan prompt terisi, langsung jalankan stream AI proyek tersebut."),
                LiveToolParamSpec("open_sheet", "BOOLEAN", "Jika true pada send_task, buka panel Workspace IDE proyek."),
                LiveToolParamSpec("limit", "INTEGER", "Batas hasil list_projects (default 12)."),
            ),
        ),
        LiveToolDescriptor(
            name = "jarvis_memory",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Sub-Agent Memori Jangka Panjang {{ASSISTANT_NAME}}: menyimpan, mengingat kembali, atau menghapus fakta/preferensi/konteks {{USER_NAME}} lintas sesi Live (action: save, recall, forget, clear_all).",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "Aksi: save, recall, forget, atau clear_all.", required = true),
                LiveToolParamSpec("key", "STRING", "Kunci singkat memori (misal 'bahasa_utama', 'kontak_darurat', 'proyek_utama')."),
                LiveToolParamSpec("value", "STRING", "Isi memori yang disimpan (wajib untuk save)."),
                LiveToolParamSpec("category", "STRING", "Kategori opsional: preference, project, person, device, general."),
                LiveToolParamSpec("query", "STRING", "Kata kunci pencarian (untuk recall)."),
                LiveToolParamSpec("id", "STRING", "ID memori opsional (untuk forget)."),
            ),
        ),
        LiveToolDescriptor(
            name = "jarvis_routine",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Otomasi Rutinitas {{ASSISTANT_NAME}}: menyimpan, melihat daftar, menghapus, dan menjalankan rangkaian makro multi-langkah tersimpan (action: save, list, run, delete).",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "Aksi: save, list, run, atau delete.", required = true),
                LiveToolParamSpec("name", "STRING", "Nama rutinitas (misal 'Mode Fokus', 'Pagi Produktif')."),
                LiveToolParamSpec("description", "STRING", "Deskripsi singkat rutinitas (untuk save)."),
                LiveToolParamSpec("steps_json", "STRING", "JSON array langkah untuk save, contoh: [{\"tool\":\"set_ringer_mode\",\"args\":{\"mode\":\"vibrate\"}},{\"tool\":\"open_app\",\"args\":{\"app_name\":\"YouTube\"}}]."),
                LiveToolParamSpec("id", "STRING", "ID rutinitas opsional (untuk run/delete)."),
            ),
        ),
        LiveToolDescriptor(
            name = "highlight_screen_area",
            aliases = setOf("annotate_screen"),
            kind = LiveToolKind.OBSERVE,
            settleDelayMs = 0L,
            description = "Menggambar anotasi visual sementara di atas layar (lingkaran, kotak, atau panah penunjuk) seperti ChatGPT SkyDive untuk menunjukkan ikon aplikasi/tombol/menu/area penting tanpa menyentuh atau mengubah aplikasi. PRIORITASKAN target (mis. 'cursor' atau nama ikon/tombol seperti 'Roblox', 'Chrome', 'OpenBot') atau index dari observe_screen agar posisi 100% eksak! Gunakan style='clear' untuk menghapus semua anotasi.",
            params = listOf(
                LiveToolParamSpec("style", "STRING", "Gaya anotasi: 'circle', 'box', 'arrow', atau 'clear'.", required = true),
                LiveToolParamSpec("target", "STRING", "PRIORITAS #1: isi 'cursor' untuk posisi kursor aktual, atau nama/label ikon aplikasi/tombol persis (mis. 'Roblox', 'Krom', 'OpenBot') agar disorot tepat di pixelBounds aslinya."),
                LiveToolParamSpec("index", "INTEGER", "PRIORITAS #2: index elemen dari observe_screen/screenAfter agar sorotan tepat membungkus elemen tersebut."),
                LiveToolParamSpec("x", "NUMBER", "DEFAULT koordinat visual: X ternormalisasi 0–1000 (0=kiri, 1000=kanan). JANGAN masukkan angka 0–1000 ke px/py!"),
                LiveToolParamSpec("y", "NUMBER", "DEFAULT koordinat visual: Y ternormalisasi 0–1000 (0=atas, 1000=bawah). JANGAN masukkan angka 0–1000 ke px/py!"),
                LiveToolParamSpec("px", "NUMBER", "HANYA untuk piksel fisik mentah yang disalin langsung dari observe_screen/screenAfter (atau piksel frame bila coord_space='frame_pixel')."),
                LiveToolParamSpec("py", "NUMBER", "HANYA untuk piksel fisik mentah yang disalin langsung dari observe_screen/screenAfter (atau piksel frame bila coord_space='frame_pixel')."),
                LiveToolParamSpec("width_px", "NUMBER", "Lebar kotak/diameter lingkaran mengikuti coord_space (default otomatis mengikuti ukuran node bila target/index dipakai, atau 180px fisik)."),
                LiveToolParamSpec("height_px", "NUMBER", "Tinggi kotak mengikuti coord_space (opsional, default mengikuti width_px)."),
                LiveToolParamSpec("end_px", "NUMBER", "Titik awal X panah mengikuti coord_space (khusus style='arrow', opsional)."),
                LiveToolParamSpec("end_py", "NUMBER", "Titik awal Y panah mengikuti coord_space (khusus style='arrow', opsional)."),
                LiveToolParamSpec("coord_space", "STRING", "DEFAULT 'normalized' untuk x/y (0–1000). Gunakan 'pixel' HANYA untuk px/py layar fisik dari observe_screen, atau 'frame_pixel' bila dimensi frame diketahui."),
                LiveToolParamSpec("label", "STRING", "Label singkat yang ditampilkan di dekat anotasi (maks 32 karakter)."),
                LiveToolParamSpec("color", "STRING", "Warna opsional: sky, emerald, amber, atau red."),
                LiveToolParamSpec("duration_ms", "INTEGER", "Durasi tampil dalam ms (600–12000, default 3200)."),
            ),
        ),
    )

    private val BY_NAME: Map<String, LiveToolDescriptor> = buildMap {
        for (d in DESCRIPTORS) {
            put(d.name, d)
            for (alias in d.aliases) {
                put(alias, d)
            }
        }
    }

    val ALL_CANONICAL_NAMES: Set<String> = DESCRIPTORS.map { it.name }.toSet()

    fun resolve(name: String): LiveToolDescriptor? = BY_NAME[name.trim()]

    fun settleDelayFor(name: String): Long = resolve(name)?.settleDelayMs ?: 0L

    fun resolvedDescription(descriptor: LiveToolDescriptor): String =
        LiveConfigRegistry.applyPersonaTokens(descriptor.description)

    fun toFunctionDeclarationsJsonArray(): JSONArray {
        val arr = JSONArray()
        for (d in DESCRIPTORS) {
            val decl = d.toFunctionDeclarationJson()
            decl.put("description", resolvedDescription(d))
            arr.put(decl)
        }
        return arr
    }
}
