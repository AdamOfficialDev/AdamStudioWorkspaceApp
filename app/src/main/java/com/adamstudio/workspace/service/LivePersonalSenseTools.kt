package com.adamstudio.workspace.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Base64
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveCapabilitiesStatus
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Play-Policy compliant personal sense tools for J.A.R.V.I.S.:
 * - Contacts lookup (`READ_CONTACTS`)
 * - Calendar read (`READ_CALENDAR`) & zero-permission Calendar create (`ACTION_INSERT`)
 * - Foreground Location (`ACCESS_COARSE_LOCATION` / `ACCESS_FINE_LOCATION`) & Google Maps navigation
 * - Physical Camera single-frame look (`CAMERA`) + Gemini Vision description
 */
internal object LivePersonalSenseTools {

    fun inspectCapabilitiesStatus(context: Context?): LiveCapabilitiesStatus {
        val ctx = context ?: return LiveCapabilitiesStatus()
        val hasContacts = hasPerm(ctx, Manifest.permission.READ_CONTACTS)
        val hasCalendar = hasPerm(ctx, Manifest.permission.READ_CALENDAR)
        val hasLocation = hasPerm(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            hasPerm(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCamera = hasPerm(ctx, Manifest.permission.CAMERA)
        val notifStatus = LiveNotificationBridge.ensureBoundStatus(ctx)
        val hasDnd = runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.isNotificationPolicyAccessGranted == true
        }.getOrDefault(false)
        val hasWriteSettings = runCatching { Settings.System.canWrite(ctx) }.getOrDefault(false)
        return LiveCapabilitiesStatus(
            notificationListenerGranted = notifStatus == NotificationListenerStatus.CONNECTED,
            notificationListenerDisconnected = notifStatus == NotificationListenerStatus.ENABLED_BUT_DISCONNECTED,
            contactsGranted = hasContacts,
            calendarGranted = hasCalendar,
            locationGranted = hasLocation,
            cameraGranted = hasCamera,
            dndPolicyGranted = hasDnd,
            writeSettingsGranted = hasWriteSettings,
        )
    }

    private fun hasPerm(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    suspend fun findContacts(
        context: Context?,
        queryRaw: String,
        limit: Int = 10,
    ): LiveActionExecutionResult = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext missingContext("Cari kontak gagal")
        if (!hasPerm(ctx, Manifest.permission.READ_CONTACTS)) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Butuh izin Kontak",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", Manifest.permission.READ_CONTACTS)
                    .put("error", "Izin Kontak (READ_CONTACTS) belum diberikan. Minta ${LiveConfigRegistry.userName} izinkan Kontak di Pengaturan Live."),
            )
        }
        val query = queryRaw.trim()
        if (query.isEmpty()) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Nama kontak kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter query nama kontak wajib diisi."),
            )
        }
        val safeLimit = limit.coerceIn(1, 25)
        data class ContactAcc(
            val name: String,
            val phones: MutableSet<String> = linkedSetOf(),
            val emails: MutableSet<String> = linkedSetOf(),
        )
        val map = LinkedHashMap<String, ContactAcc>()

        var lastQueryError: String? = null
        val phoneQueryOk = runCatching {
            val uri = Uri.withAppendedPath(
                ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI,
                Uri.encode(query),
            )
            val proj = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            ctx.contentResolver.query(
                uri,
                proj,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { c ->
                val idIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext() && map.size < safeLimit) {
                    val cid = if (idIdx >= 0) c.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) c.getString(nameIdx).orEmpty().trim() else ""
                    val phone = if (numIdx >= 0) c.getString(numIdx).orEmpty().trim() else ""
                    if (name.isBlank()) continue
                    val acc = map.getOrPut(cid.ifBlank { name.lowercase() }) { ContactAcc(name = name) }
                    if (phone.isNotBlank()) acc.phones.add(phone)
                }
            }
            true
        }.onFailure { lastQueryError = it.message }.getOrDefault(false)

        // Also check email contacts if phone filter didn't reach limit
        var emailQueryOk = true
        if (map.size < safeLimit) {
            emailQueryOk = runCatching {
                val uri = Uri.withAppendedPath(
                    ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI,
                    Uri.encode(query),
                )
                val proj = arrayOf(
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                )
                ctx.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                    val idIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                    val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME)
                    val emailIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    while (c.moveToNext() && map.size < safeLimit) {
                        val cid = if (idIdx >= 0) c.getString(idIdx).orEmpty() else ""
                        val name = if (nameIdx >= 0) c.getString(nameIdx).orEmpty().trim() else ""
                        val email = if (emailIdx >= 0) c.getString(emailIdx).orEmpty().trim() else ""
                        if (name.isBlank()) continue
                        val acc = map.getOrPut(cid.ifBlank { name.lowercase() }) { ContactAcc(name = name) }
                        if (email.isNotBlank()) acc.emails.add(email)
                    }
                }
                true
            }.onFailure { lastQueryError = it.message }.getOrDefault(false)
        }

        if (!phoneQueryOk && !emailQueryOk) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Gagal membaca kontak",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", lastQueryError?.ifBlank { null } ?: "Penyedia kontak tidak merespons."),
            )
        }

        val arr = JSONArray()
        map.values.take(safeLimit).forEach { acc ->
            arr.put(
                JSONObject()
                    .put("name", acc.name)
                    .put("phones", JSONArray(acc.phones.toList()))
                    .put("emails", JSONArray(acc.emails.toList())),
            )
        }
        LiveActionExecutionResult(
            summaryLabel = "${arr.length()} kontak cocok",
            responseJson = JSONObject()
                .put("ok", true)
                .put("query", query)
                .put("count", arr.length())
                .put("contacts", arr)
                .apply {
                    if (!phoneQueryOk || !emailQueryOk) {
                        put("warning", "Sebagian indeks kontak gagal dibaca: ${lastQueryError.orEmpty()}")
                    }
                },
        )
    }

    suspend fun getUpcomingEvents(
        context: Context?,
        daysAhead: Int = 7,
        limit: Int = 12,
    ): LiveActionExecutionResult = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext missingContext("Baca kalender gagal")
        if (!hasPerm(ctx, Manifest.permission.READ_CALENDAR)) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Butuh izin Kalender",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", Manifest.permission.READ_CALENDAR)
                    .put("error", "Izin Kalender (READ_CALENDAR) belum diberikan. Minta ${LiveConfigRegistry.userName} izinkan Kalender di Pengaturan Live."),
            )
        }
        val safeDays = daysAhead.coerceIn(1, 60)
        val safeLimit = limit.coerceIn(1, 30)
        val now = System.currentTimeMillis()
        val endMs = now + safeDays * 86_400_000L
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm", Locale.getDefault())
        val arr = JSONArray()

        val queryOk = runCatching {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            android.content.ContentUris.appendId(builder, now)
            android.content.ContentUris.appendId(builder, endMs)
            val projection = arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.ALL_DAY,
            )
            ctx.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                val titleIdx = c.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = c.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = c.getColumnIndex(CalendarContract.Instances.END)
                val locIdx = c.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val allDayIdx = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                while (c.moveToNext() && arr.length() < safeLimit) {
                    val title = if (titleIdx >= 0) c.getString(titleIdx).orEmpty().trim() else ""
                    val begin = if (beginIdx >= 0) c.getLong(beginIdx) else 0L
                    val end = if (endIdx >= 0) c.getLong(endIdx) else begin
                    val loc = if (locIdx >= 0) c.getString(locIdx).orEmpty().trim() else ""
                    val allDay = if (allDayIdx >= 0) c.getInt(allDayIdx) == 1 else false
                    if (title.isBlank()) continue
                    arr.put(
                        JSONObject()
                            .put("title", title)
                            .put("startMs", begin)
                            .put("endMs", end)
                            .put("startFormatted", fmt.format(Date(begin)))
                            .put("location", loc)
                            .put("allDay", allDay),
                    )
                }
            }
            true
        }.getOrDefault(false)

        if (!queryOk) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Gagal membaca kalender",
                responseJson = JSONObject().put("ok", false).put("error", "Penyedia kalender tidak merespons."),
            )
        }
        LiveActionExecutionResult(
            summaryLabel = "${arr.length()} agenda ($safeDays hari)",
            responseJson = JSONObject()
                .put("ok", true)
                .put("daysAhead", safeDays)
                .put("count", arr.length())
                .put("events", arr),
        )
    }

    fun createCalendarEvent(
        context: Context?,
        title: String,
        startOffsetMinutes: Int = 60,
        durationMinutes: Int = 60,
        location: String = "",
        description: String = "",
    ): LiveActionExecutionResult {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Judul agenda kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter title wajib diisi."),
            )
        }
        val ctx = context ?: return missingContext("Buat agenda gagal")
        val now = System.currentTimeMillis()
        val startMs = now + startOffsetMinutes.coerceIn(0, 525_600) * 60_000L
        val endMs = startMs + durationMinutes.coerceIn(5, 1440) * 60_000L
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, cleanTitle)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            if (location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location.trim())
            if (description.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, description.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "kalender")
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Buka form agenda: ${cleanTitle.take(24)}" else "Gagal membuka kalender",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("openedFormOnly", launchResult.ok)
                .put("completed", false)
                .put("verified", false)
                .put("taskState", if (launchResult.ok) "OPENED_FORM_ONLY" else "FAILED")
                .put("title", cleanTitle)
                .put("startMs", startMs)
                .put("endMs", endMs)
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (launchResult.ok) {
                        put(
                            "note",
                            "Form agenda kalender baru dibuka di layar (BELUM tersimpan). " +
                                "Jika harus langsung tersimpan, panggil delegate_ui_mission untuk mengetuk Simpan/Save; " +
                                "jika tidak, beri tahu pengguna form baru disiapkan.",
                        )
                    } else {
                        put("error", launchResult.error.ifBlank { "Aplikasi Kalender tidak tersedia." })
                    }
                },
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(context: Context?): LiveActionExecutionResult = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext missingContext("Lokasi gagal")
        val hasFine = hasPerm(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = hasPerm(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!hasFine && !hasCoarse) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Butuh izin Lokasi",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", Manifest.permission.ACCESS_COARSE_LOCATION)
                    .put("error", "Izin Lokasi belum diberikan. Minta ${LiveConfigRegistry.userName} izinkan Lokasi di Pengaturan Live."),
            )
        }
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@withContext LiveActionExecutionResult(
                summaryLabel = "Layanan lokasi tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "LocationManager tidak tersedia."),
            )
        val providers = buildList {
            if (hasFine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        val nowMs = System.currentTimeMillis()
        val staleThresholdMs = 10L * 60L * 1000L
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            val curBest = best
            if (curBest == null || loc.time > curBest.time) {
                best = loc
            }
        }
        if (best == null || nowMs - best.time > staleThresholdMs) {
            val fresh = requestFreshLocationFix(ctx, lm, providers)
            if (fresh != null) {
                best = fresh
            }
        }
        val loc = best ?: return@withContext LiveActionExecutionResult(
            summaryLabel = "Lokasi belum terbaca",
            responseJson = JSONObject()
                .put("ok", false)
                .put("error", "GPS/Lokasi belum berhasil mendapatkan posisi saat ini. Pastikan layanan Lokasi aktif dan coba di area terbuka."),
        )
        val addressText = runCatching {
            if (!Geocoder.isPresent()) return@runCatching ""
            val geocoder = Geocoder(ctx, Locale.getDefault())
            @Suppress("DEPRECATION")
            val list = geocoder.getFromLocation(loc.latitude, loc.longitude, 1)
            list?.firstOrNull()?.let { addr ->
                listOfNotNull(
                    addr.thoroughfare,
                    addr.subLocality,
                    addr.locality,
                    addr.adminArea,
                    addr.countryName,
                ).distinct().joinToString(", ")
            }.orEmpty()
        }.getOrDefault("")

        LiveActionExecutionResult(
            summaryLabel = if (addressText.isNotBlank()) "Lokasi: ${addressText.take(28)}" else "Lokasi terbaca",
            responseJson = JSONObject()
                .put("ok", true)
                .put("latitude", loc.latitude)
                .put("longitude", loc.longitude)
                .put("accuracyMeters", loc.accuracy.toDouble())
                .put("provider", loc.provider.orEmpty())
                .put("address", addressText),
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestFreshLocationFix(
        ctx: Context,
        lm: LocationManager,
        providers: List<String>,
    ): Location? {
        val activeProvider = providers.firstOrNull { p ->
            p != LocationManager.PASSIVE_PROVIDER &&
                runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)
        } ?: return null

        return withTimeoutOrNull(4_500L) {
            suspendCancellableCoroutine { cont ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { runCatching { signal.cancel() } }
                    runCatching {
                        lm.getCurrentLocation(
                            activeProvider,
                            signal,
                            ContextCompat.getMainExecutor(ctx),
                        ) { fix ->
                            if (cont.isActive) cont.resume(fix)
                        }
                    }.onFailure {
                        if (cont.isActive) cont.resume(null)
                    }
                } else {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            runCatching { lm.removeUpdates(this) }
                            if (cont.isActive) cont.resume(location)
                        }
                    }
                    cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                    runCatching {
                        @Suppress("DEPRECATION")
                        lm.requestSingleUpdate(activeProvider, listener, Looper.getMainLooper())
                    }.onFailure {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
    }

    fun navigateMaps(
        context: Context?,
        destinationRaw: String,
        modeRaw: String = "driving",
    ): LiveActionExecutionResult {
        val destination = destinationRaw.trim()
        if (destination.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Tujuan kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter destination wajib diisi."),
            )
        }
        val ctx = context ?: return missingContext("Navigasi gagal")
        val modeCode = when (modeRaw.trim().lowercase()) {
            "walking", "walk", "jalan" -> "w"
            "bicycling", "bike", "sepeda" -> "b"
            "two_wheeler", "motor", "motorcycle" -> "l"
            else -> "d"
        }
        val encoded = Uri.encode(destination)
        val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded&mode=$modeCode")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        var launchResult = LiveBalGuard.launchActivitySafely(ctx, navIntent, "Google Maps")
        if (!launchResult.ok) {
            val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launchResult = LiveBalGuard.launchActivitySafely(ctx, geoIntent, "Peta")
        }
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Navigasi ke ${destination.take(24)}" else "Gagal buka Maps",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("destination", destination)
                .put("mode", modeRaw.ifBlank { "driving" })
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Aplikasi peta tidak tersedia." })
                },
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun captureCameraLook(
        context: Context?,
        lensRaw: String = "back",
        promptRaw: String = "",
        settings: AppSettings? = null,
        keyPoolManager: KeyPoolCooldownManager? = null,
        httpClient: OkHttpClient? = null,
    ): LiveActionExecutionResult = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext missingContext("Kamera gagal")
        if (!hasPerm(ctx, Manifest.permission.CAMERA)) {
            return@withContext LiveActionExecutionResult(
                summaryLabel = "Butuh izin Kamera",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", Manifest.permission.CAMERA)
                    .put("error", "Izin Kamera (CAMERA) belum diberikan. Minta ${LiveConfigRegistry.userName} izinkan Kamera di Pengaturan Live."),
            )
        }
        val lens = if (lensRaw.trim().lowercase() in setOf("front", "depan", "selfie")) "front" else "back"
        val targetFacing = if (lens == "front") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return@withContext LiveActionExecutionResult(
                summaryLabel = "Kamera tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "CameraManager tidak tersedia."),
            )
        val cameraId = runCatching {
            cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: cm.cameraIdList.firstOrNull()
        }.getOrNull() ?: return@withContext LiveActionExecutionResult(
            summaryLabel = "Tidak ada kamera",
            responseJson = JSONObject().put("ok", false).put("error", "Perangkat tidak memiliki kamera aktif."),
        )

        val jpegBytes = withTimeoutOrNull(7_000L) {
            captureSingleJpeg(cm, cameraId)
        } ?: return@withContext LiveActionExecutionResult(
            summaryLabel = "Kamera timeout",
            responseJson = JSONObject().put("ok", false).put("error", "Gagal mengambil gambar dari kamera (timeout atau kamera sedang dipakai aplikasi lain)."),
        )

        val savedPath = runCatching {
            val outDir = File(ctx.cacheDir, "jarvis_camera").apply { if (!exists()) mkdirs() }
            pruneOldCameraFiles(outDir)
            val outFile = File(outDir, "look_${System.currentTimeMillis()}.jpg")
            outFile.writeBytes(jpegBytes)
            outFile.absolutePath
        }.getOrDefault("")

        val visionPrompt = promptRaw.trim().ifBlank {
            "Describe accurately and concisely what is visible in this camera photo so ${LiveConfigRegistry.assistantName} can answer ${LiveConfigRegistry.userName} clearly."
        }
        var visionAnalysis = ""
        var visionError = ""
        if (settings == null || keyPoolManager == null) {
            visionError = "Konfigurasi API Gemini belum tersedia untuk menganalisis foto kamera."
        } else {
            val keys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
            if (keys.isEmpty()) {
                visionError = "API key Gemini belum dikonfigurasi untuk menganalisis foto kamera."
            } else {
                val client = httpClient
                if (client == null) {
                    visionError = "Shared OkHttpClient belum tersedia untuk analisis kamera."
                } else {
                    val res = analyzeJpegWithGemini(
                        jpegBytes = jpegBytes,
                        prompt = visionPrompt,
                        preferredModel = settings.tieredFastModel.ifBlank { ModelCatalog.DEFAULT_MODEL_ID },
                        keys = keys,
                        geminiBaseUrl = settings.geminiBaseUrl,
                        keyPoolManager = keyPoolManager,
                        httpClient = client,
                    )
                    res.onSuccess { visionAnalysis = it }.onFailure { visionError = it.message.orEmpty() }
                }
            }
        }

        val analysisFailed = visionAnalysis.isBlank() && visionError.isNotBlank()
        LiveActionExecutionResult(
            summaryLabel = when {
                analysisFailed -> "Analisis kamera gagal"
                visionAnalysis.isNotBlank() -> "Lihat kamera ($lens)"
                else -> "Foto kamera ($lens)"
            },
            responseJson = JSONObject()
                .put("ok", !analysisFailed)
                .put("lens", lens)
                .put("bytes", jpegBytes.size)
                .put("savedPath", savedPath)
                .put("analysis", visionAnalysis)
                .put("verified", visionAnalysis.isNotBlank())
                .apply {
                    if (analysisFailed) {
                        put("capturedOnly", true)
                        put("visionNote", visionError)
                        put("error", "Foto berhasil diambil ke $savedPath, tetapi analisis AI gagal: $visionError")
                    }
                },
        )
    }

    private fun pruneOldCameraFiles(outDir: File) {
        val now = System.currentTimeMillis()
        val maxAgeMs = 10L * 60L * 1000L
        val files = outDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.forEachIndexed { idx, file ->
            if (idx >= 3 || now - file.lastModified() > maxAgeMs) {
                runCatching { file.delete() }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun captureSingleJpeg(cm: CameraManager, cameraId: String): ByteArray? {
        val thread = HandlerThread("JarvisCameraLook").apply { start() }
        val handler = Handler(thread.looper)
        val cameraLock = Any()
        var reader: ImageReader? = null
        var device: CameraDevice? = null
        var closed = false
        return try {
            suspendCancellableCoroutine { cont ->
                reader = ImageReader.newInstance(1280, 720, ImageFormat.JPEG, 2)
                reader?.setOnImageAvailableListener({ r ->
                    val bytes = synchronized(cameraLock) {
                        if (closed) return@synchronized null
                        val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@synchronized null
                        try {
                            val buf = img.planes.firstOrNull()?.buffer ?: return@synchronized null
                            ByteArray(buf.remaining()).also { buf.get(it) }
                        } catch (_: Throwable) {
                            null
                        } finally {
                            runCatching { img.close() }
                        }
                    }
                    if (bytes != null && cont.isActive) cont.resume(bytes)
                }, handler)

                val stateCb = object : CameraDevice.StateCallback() {
                    override fun onOpened(cam: CameraDevice) {
                        val surface = synchronized(cameraLock) {
                            if (closed) {
                                runCatching { cam.close() }
                                return
                            }
                            device = cam
                            reader?.surface
                        }
                        if (surface == null) {
                            if (cont.isActive) cont.resume(null)
                            return
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            cam.createCaptureSession(
                                listOf(surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        runCatching {
                                            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                                addTarget(surface)
                                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                            }.build()
                                            session.capture(
                                                req,
                                                createFailFastCaptureCallback {
                                                    if (cont.isActive) cont.resume(null)
                                                },
                                                handler,
                                            )
                                        }.onFailure {
                                            if (cont.isActive) cont.resume(null)
                                        }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                },
                                handler,
                            )
                        }.onFailure {
                            if (cont.isActive) cont.resume(null)
                        }
                    }

                    override fun onDisconnected(cam: CameraDevice) {
                        synchronized(cameraLock) {
                            if (device === cam) device = null
                        }
                        runCatching { cam.close() }
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onError(cam: CameraDevice, error: Int) {
                        synchronized(cameraLock) {
                            if (device === cam) device = null
                        }
                        runCatching { cam.close() }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                runCatching { cm.openCamera(cameraId, stateCb, handler) }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        } finally {
            synchronized(cameraLock) {
                closed = true
                runCatching { device?.close() }
                runCatching { reader?.close() }
            }
            runCatching { thread.quitSafely() }
        }
    }

    private suspend fun analyzeJpegWithGemini(
        jpegBytes: ByteArray,
        prompt: String,
        preferredModel: String,
        keys: List<String>,
        geminiBaseUrl: String,
        keyPoolManager: KeyPoolCooldownManager,
        httpClient: OkHttpClient,
    ): Result<String> {
        val model = ModelCatalog.normalizeModelIdInput(preferredModel).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val path = LiveConfigRegistry.networkConfig.generateContentPathTemplate
            .replace("{{MODEL}}", URLEncoder.encode(model, "UTF-8"))
        val endpoint = "$baseUrl$path"
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", prompt))
                            .put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", "image/jpeg")
                                        .put("data", b64),
                                ),
                            ),
                    ),
            ),
        ).put("generationConfig", JSONObject().put("maxOutputTokens", LiveConfigRegistry.tuning.visionMaxOutputTokens))

        val candidates = keyPoolManager.buildOrderedCandidates(keys, targetModel = model)
        var lastErr = "Gagal menganalisis gambar kamera."
        for (cand in candidates.take(LiveConfigRegistry.tuning.visionMaxCandidates)) {
            val req = Request.Builder()
                .url(endpoint)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", cand.key)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val text = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                        val sb = StringBuilder()
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val p = parts.optJSONObject(i) ?: continue
                                if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
                            }
                        }
                        sb.toString().trim().takeIf { it.isNotEmpty() }
                    } else {
                        lastErr = "HTTP ${resp.code}"
                        null
                    }
                }
            }.onFailure { lastErr = it.message ?: lastErr }.getOrNull()
            if (text != null) return Result.success(text)
        }
        return Result.failure(IllegalStateException(lastErr))
    }

    internal fun createFailFastCaptureCallback(
        onFailed: () -> Unit,
    ): CameraCaptureSession.CaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure,
        ) {
            onFailed()
        }

        override fun onCaptureSequenceAborted(
            session: CameraCaptureSession,
            sequenceId: Int,
        ) {
            onFailed()
        }
    }

    private fun missingContext(label: String) = LiveActionExecutionResult(
        summaryLabel = label,
        responseJson = JSONObject().put("ok", false).put("error", "Context Android tidak tersedia."),
    )
}
