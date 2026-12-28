package com.adamstudio.workspace.harness.live

import org.json.JSONArray

/**
 * Single source of truth registry for all 25 canonical Gemini Live device-control tools
 * plus backward-compatible aliases (`get_screen_elements` -> `observe_screen`).
 *
 * `GeminiLiveProtocol.buildDeviceControlToolsJson()` reads directly from this registry so
 * tool schemas and runtime dispatch can never drift apart.
 */
object LiveToolRegistry {

    val DESCRIPTORS: List<LiveToolDescriptor> = listOf(
        LiveToolDescriptor(
            name = "observe_screen",
            kind = LiveToolKind.OBSERVE,
            aliases = setOf("get_screen_elements"),
            description = "WAJIB dibaca sebelum mengetuk/mengetik/menggulir layar. Memindai seluruh jendela aktif (aplikasi, dialog, popup, keyboard) dalam koordinat fisik layar penuh (real_display_0_1000) dan mengembalikan daftar elemen bernomor (index, text, desc, hint, state, viewId, bounds, x, y).",
            params = listOf(
                LiveToolParamSpec("max_elements", "INTEGER", "Maksimal jumlah elemen (10–120, default 90)."),
            ),
        ),
        LiveToolDescriptor(
            name = "tap_node",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 280L,
            description = "Mengetuk elemen secara presisi di titik tengah piksel aslinya memakai nomor index dari observe_screen atau screenAfter terakhir. Langsung eksekusi tanpa konfirmasi. Dilarang untuk membuka/pindah aplikasi (pakai open_app).",
            params = listOf(
                LiveToolParamSpec("index", "INTEGER", "Nomor index elemen dari snapshot layar terakhir.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "tap_element",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 280L,
            description = "Mengetuk tombol/elemen dengan pencocokan cerdas dwibahasa (misal 'komentar', 'like', 'cari', 'profil', 'video') terhadap teks, contentDescription, hint, dan viewId — tahan terhadap angka counter bergerak di video TikTok/YouTube. Jangan dipakai untuk pindah aplikasi.",
            params = listOf(
                LiveToolParamSpec("text", "STRING", "Label, deskripsi, atau kata kunci elemen (ID/EN).", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "tap_screen",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 280L,
            description = "PILIHAN TERAKHIR: mengetuk koordinat fisik layar penuh 0–1000 (termasuk status bar & navigation bar). Jangan dipakai jika elemen ada di observe_screen (pakai tap_node / tap_element) dan jangan dipakai untuk membuka aplikasi.",
            params = listOf(
                LiveToolParamSpec("x", "NUMBER", "Koordinat X fisik layar kiri-ke-kanan (0–1000).", required = true),
                LiveToolParamSpec("y", "NUMBER", "Koordinat Y fisik layar atas-ke-bawah (0–1000).", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "long_press",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 300L,
            description = "Menekan dan menahan elemen atau koordinat layar (menu konteks, seleksi pesan, atau icon). Berikan salah satu: index, text, atau pasangan x+y.",
            params = listOf(
                LiveToolParamSpec("index", "INTEGER", "Nomor index elemen dari observe_screen."),
                LiveToolParamSpec("text", "STRING", "Label/teks elemen yang ditahan."),
                LiveToolParamSpec("x", "NUMBER", "Koordinat X (0–1000)."),
                LiveToolParamSpec("y", "NUMBER", "Koordinat Y (0–1000)."),
                LiveToolParamSpec("duration_ms", "INTEGER", "Durasi tahan dalam ms (450–2000, default 700)."),
            ),
        ),
        LiveToolDescriptor(
            name = "double_tap",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 280L,
            description = "Mengetuk dua kali koordinat fisik layar 0–1000 (misalnya like video atau zoom).",
            params = listOf(
                LiveToolParamSpec("x", "NUMBER", "Koordinat X (0–1000).", required = true),
                LiveToolParamSpec("y", "NUMBER", "Koordinat Y (0–1000).", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "swipe_scroll",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 380L,
            description = "Menggulir atau menggeser layar ke arah tertentu. Gunakan down untuk membaca ke bawah atau pindah video berikutnya.",
            params = listOf(
                LiveToolParamSpec("direction", "STRING", "Salah satu: down, up, left, right.", required = true),
                LiveToolParamSpec("amount", "STRING", "Jarak scroll: small, medium, atau large (default medium)."),
            ),
        ),
        LiveToolDescriptor(
            name = "drag_swipe",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 380L,
            description = "Menggeser jari dari satu titik ke titik lain (koordinat fisik 0–1000) untuk slider, drawer, carousel, atau memindahkan item.",
            params = listOf(
                LiveToolParamSpec("start_x", "NUMBER", "X awal (0–1000).", required = true),
                LiveToolParamSpec("start_y", "NUMBER", "Y awal (0–1000).", required = true),
                LiveToolParamSpec("end_x", "NUMBER", "X akhir (0–1000).", required = true),
                LiveToolParamSpec("end_y", "NUMBER", "Y akhir (0–1000).", required = true),
                LiveToolParamSpec("duration_ms", "INTEGER", "Durasi geser ms (120–1500, default 350)."),
            ),
        ),
        LiveToolDescriptor(
            name = "type_text",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 280L,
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
            settleDelayMs = 280L,
            description = "Menekan tombol keyboard/editing: enter, search, go, done, send, backspace, dismiss_keyboard, copy, paste, cut, atau select_all.",
            params = listOf(
                LiveToolParamSpec("key", "STRING", "Nama tombol.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "global_action",
            kind = LiveToolKind.UI_MUTATION,
            settleDelayMs = 420L,
            description = "Menjalankan aksi sistem Android: back, home, recents, notifications, quick_settings, power_dialog, lock_screen, atau take_screenshot.",
            params = listOf(
                LiveToolParamSpec("action", "STRING", "Nama aksi sistem.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "wait_ms",
            kind = LiveToolKind.WAIT,
            description = "Menunggu singkat (100–3000 ms) saat layar sedang memuat atau animasi berjalan.",
            params = listOf(
                LiveToolParamSpec("ms", "INTEGER", "Durasi tunggu dalam milidetik."),
            ),
        ),
        LiveToolDescriptor(
            name = "open_app",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 750L,
            description = "WAJIB digunakan setiap kali pengguna meminta membuka atau pindah ke aplikasi lain (WhatsApp/WA, Instagram/IG, TikTok/TT, YouTube/YT, Chrome, Kamera, dll.). JANGAN dipakai untuk 'buka setting/pengaturan' saat pengguna sedang di dalam aplikasi pihak ketiga (itu pengaturan in-app — gunakan observe_screen / tap_node / tap_element), kecuali pengguna secara eksplisit meminta aplikasi Pengaturan HP/Android (set is_system_explicit=true).",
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
            settleDelayMs = 750L,
            description = "Membuka tautan http/https di browser atau aplikasi terkait.",
            params = listOf(
                LiveToolParamSpec("url", "STRING", "URL lengkap dengan http:// atau https://.", required = true),
            ),
        ),
        LiveToolDescriptor(
            name = "open_settings",
            kind = LiveToolKind.APP_SWITCH,
            settleDelayMs = 750L,
            description = "HANYA untuk Pengaturan SISTEM Android HP (wifi, bluetooth, display, sound, battery, apps, accessibility, location, airplane, date, storage, network, atau main). JANGAN dipakai saat pengguna sedang di dalam TikTok/WhatsApp/IG/YT dan bilang 'buka setting' untuk akun/aplikasi itu (pakai observe_screen / tap_node / tap_element). Untuk page='main' dari dalam aplikasi lain, set is_system_explicit=true HANYA jika pengguna eksplisit meminta pengaturan HP/Android.",
            params = listOf(
                LiveToolParamSpec("page", "STRING", "Nama halaman pengaturan sistem Android."),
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
            description = "Membuat alarm di aplikasi Jam pengguna.",
            params = listOf(
                LiveToolParamSpec("hour", "INTEGER", "Jam (0–23).", required = true),
                LiveToolParamSpec("minute", "INTEGER", "Menit (0–59).", required = true),
                LiveToolParamSpec("label", "STRING", "Label alarm opsional."),
            ),
        ),
        LiveToolDescriptor(
            name = "set_timer",
            kind = LiveToolKind.SYSTEM_MUTATION,
            description = "Memasang timer hitung mundur di aplikasi Jam pengguna.",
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

    fun toFunctionDeclarationsJsonArray(): JSONArray {
        val arr = JSONArray()
        for (d in DESCRIPTORS) {
            arr.put(d.toFunctionDeclarationJson())
        }
        return arr
    }
}
