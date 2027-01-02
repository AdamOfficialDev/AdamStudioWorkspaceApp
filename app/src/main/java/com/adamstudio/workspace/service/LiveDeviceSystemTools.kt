package com.adamstudio.workspace.service

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Handles standard Android system intents, hardware controls, telemetry, and clipboard tools
 * invoked by [LiveDeviceActionExecutor]. Split cleanly from Accessibility UI gestures so every
 * tool remains independently testable and modular.
 */
internal object LiveDeviceSystemTools {

    fun openSettings(context: Context?, pageRaw: String, packageNameRaw: String = ""): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Pengaturan gagal")
        val cleanPage = pageRaw.trim().lowercase().ifBlank { "main" }
        val action = resolveSettingsAction(cleanPage)
            ?: return LiveActionExecutionResult(
                summaryLabel = "Halaman pengaturan tidak dikenal",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put(
                        "error",
                        "Halaman '$pageRaw' tidak didukung. Gunakan: main, wifi, bluetooth, display, sound, battery, apps, app_info, notifications, notification_access, dnd, write_settings, security, privacy, accessibility, location, airplane, date, storage, network, language, keyboard, atau developer.",
                    ),
            )
        val intent = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS || action == Settings.ACTION_MANAGE_WRITE_SETTINGS) {
                val rawPkg = packageNameRaw.trim().ifBlank {
                    if (action == Settings.ACTION_MANAGE_WRITE_SETTINGS) {
                        ctx.packageName
                    } else {
                        LiveDeviceControlBridge.activeService?.getCurrentForegroundPackage().orEmpty()
                    }
                }
                val validPkg = rawPkg.takeIf { it.matches(PACKAGE_NAME_REGEX) }
                if (validPkg != null) {
                    data = Uri.fromParts("package", validPkg, null)
                }
            }
        }
        val effectiveIntent = if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS && intent.data == null) {
            Intent(Settings.ACTION_APPLICATION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        } else {
            intent
        }
        val label = pageRaw.trim().ifBlank { "main" }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, effectiveIntent, "pengaturan '$label'")
        val fgPkg = if (launchResult.ok) {
            LiveDeviceControlBridge.activeService?.getCurrentForegroundPackage().orEmpty()
        } else {
            ""
        }
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Buka Pengaturan ($label)" else "Gagal buka Pengaturan",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("page", label)
                .put("taskState", if (launchResult.ok) "OPENED_SCREEN" else "FAILED")
                .apply {
                    effectiveIntent.data?.schemeSpecificPart?.let { put("packageName", it) }
                    if (fgPkg.isNotBlank()) put("foregroundPackage", fgPkg)
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Sistem menolak membuka halaman pengaturan '$label'." })
                },
        )
    }

    fun shareText(context: Context?, text: String, title: String = "Bagikan"): LiveActionExecutionResult {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Teks kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter text wajib diisi."),
            )
        }
        val ctx = context ?: return missingContext("Gagal berbagi teks")
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, clean)
        }
        val chooser = Intent.createChooser(sendIntent, title.ifBlank { "Bagikan" }).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, chooser, "menu berbagi")
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Membagikan teks" else "Gagal membagikan teks",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("length", clean.length)
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Tidak ada aplikasi yang bisa menerima teks." })
                },
        )
    }

    fun dialNumber(context: Context?, rawNumber: String): LiveActionExecutionResult {
        val sanitized = sanitizePhoneNumber(rawNumber)
        if (sanitized == null) {
            return LiveActionExecutionResult(
                summaryLabel = "Nomor tidak valid",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Nomor telepon tidak valid. Gunakan angka (opsional diawali +)."),
            )
        }
        val ctx = context ?: return missingContext("Gagal membuka telepon")
        // Safety rule: ALWAYS use ACTION_DIAL (opens dialer for user confirmation), never silent ACTION_CALL.
        // Use Uri.fromParts so USSD codes containing '#' (e.g. *123#) are not truncated as URL fragments.
        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", sanitized, null)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "dialer")
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Buka dialer $sanitized" else "Gagal buka dialer",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("number", sanitized)
                .put("mode", "dialer_confirmation")
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Aplikasi telepon tidak tersedia." })
                },
        )
    }

    fun setAlarm(
        context: Context?,
        hour: Int,
        minute: Int,
        label: String,
    ): LiveActionExecutionResult {
        if (hour !in 0..23 || minute !in 0..59) {
            return LiveActionExecutionResult(
                summaryLabel = "Jam alarm tidak valid",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Jam harus 0–23 dan menit 0–59."),
            )
        }
        val ctx = context ?: return missingContext("Gagal memasang alarm")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "alarm")
        val formatted = "%02d:%02d".format(hour, minute)
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Buka form alarm $formatted" else "Gagal pasang alarm",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("openedFormOnly", launchResult.ok)
                .put("completed", false)
                .put("verified", false)
                .put("taskState", if (launchResult.ok) "OPENED_FORM_ONLY" else "FAILED")
                .put("time", formatted)
                .put("label", label.trim())
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (launchResult.ok) {
                        put(
                            "note",
                            "Form alarm $formatted baru dibuka di layar (BELUM otomatis tersimpan). " +
                                "Jika target harus langsung tersimpan/aktif sekarang, panggil delegate_ui_mission untuk mengetuk Simpan/Save atau memverifikasi alarm aktif; " +
                                "jika menunggu konfirmasi pengguna, sampaikan jujur bahwa form alarm baru disiapkan.",
                        )
                    } else {
                        put("error", launchResult.error.ifBlank { "Aplikasi jam/alarm tidak merespons." })
                    }
                },
        )
    }

    fun setTimer(
        context: Context?,
        seconds: Int,
        label: String,
    ): LiveActionExecutionResult {
        if (seconds !in 1..86_400) {
            return LiveActionExecutionResult(
                summaryLabel = "Durasi timer tidak valid",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Durasi timer harus antara 1 sampai 86400 detik."),
            )
        }
        val ctx = context ?: return missingContext("Gagal memasang timer")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "timer")
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Buka form timer ${seconds}d" else "Gagal pasang timer",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("openedFormOnly", launchResult.ok)
                .put("completed", false)
                .put("verified", false)
                .put("taskState", if (launchResult.ok) "OPENED_FORM_ONLY" else "FAILED")
                .put("seconds", seconds)
                .put("label", label.trim())
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (launchResult.ok) {
                        put(
                            "note",
                            "Form timer ${seconds}d baru dibuka di layar (BELUM otomatis berjalan). " +
                                "Jika timer harus langsung dimulai sekarang, lanjutkan dengan delegate_ui_mission untuk menekan Mulai/Start.",
                        )
                    } else {
                        put("error", launchResult.error.ifBlank { "Aplikasi jam/timer tidak merespons." })
                    }
                },
        )
    }

    fun getDeviceState(context: Context?): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Status perangkat gagal")
        val json = JSONObject().put("ok", true)

        val partialErrors = org.json.JSONArray()

        runCatching {
            val batteryIntent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            if (level >= 0 && scale > 0) {
                json.put("batteryPercent", ((level * 100f) / scale).roundToInt())
            }
            json.put(
                "charging",
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL,
            )
        }.onFailure { partialErrors.put("battery") }

        runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val caps = cm?.getNetworkCapabilities(network)
            val netType = when {
                caps == null -> "offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "connected"
            }
            json.put("network", netType)
        }.onFailure { partialErrors.put("network") }

        runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                json.put("mediaVolumePercent", streamPercent(am, AudioManager.STREAM_MUSIC))
                json.put("ringVolumePercent", streamPercent(am, AudioManager.STREAM_RING))
                json.put("alarmVolumePercent", streamPercent(am, AudioManager.STREAM_ALARM))
                json.put(
                    "ringerMode",
                    when (am.ringerMode) {
                        AudioManager.RINGER_MODE_SILENT -> "silent"
                        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                        else -> "normal"
                    },
                )
            }
        }.onFailure { partialErrors.put("audio") }

        runCatching {
            val brightness = Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            json.put("brightnessPercent", ((brightness / 255f) * 100f).roundToInt().coerceIn(0, 100))
        }.onFailure { partialErrors.put("brightness") }

        if (partialErrors.length() > 0) {
            json.put("partialErrors", partialErrors)
        }
        json.put("accessibilityActive", LiveDeviceControlBridge.activeService != null)
        json.put("keyboardOpen", LiveDeviceControlBridge.activeService?.isKeyboardOpen() == true)
        json.put("androidSdk", Build.VERSION.SDK_INT)

        return LiveActionExecutionResult(
            summaryLabel = "Cek status HP",
            responseJson = json,
        )
    }

    fun mediaControl(context: Context?, actionRaw: String): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Kontrol media gagal")
        val clean = actionRaw.trim().lowercase()
        val keyCode = when (clean) {
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return LiveActionExecutionResult(
                summaryLabel = "Aksi media tidak valid",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Aksi media tidak dikenal. Gunakan play_pause, play, pause, next, previous, atau stop."),
            )
        }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return LiveActionExecutionResult(
                summaryLabel = "AudioManager tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "Layanan audio tidak tersedia."),
            )
        var err: Throwable? = null
        val ok = runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true
        }.onFailure { err = it }.getOrDefault(false)
        return LiveActionExecutionResult(
            summaryLabel = if (ok) "Media: $clean" else "Gagal kontrol media",
            responseJson = JSONObject()
                .put("ok", ok)
                .put("action", clean)
                .apply {
                    if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem menolak perintah media '$clean'.")
                },
        )
    }

    fun adjustVolume(
        context: Context?,
        streamRaw: String,
        actionRaw: String,
        percent: Int?,
    ): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Atur volume gagal")
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return LiveActionExecutionResult(
                summaryLabel = "AudioManager tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "Layanan audio tidak tersedia."),
            )
        val streamName = streamRaw.trim().lowercase().ifBlank { "media" }
        val stream = when (streamName) {
            "media", "music" -> AudioManager.STREAM_MUSIC
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> return LiveActionExecutionResult(
                summaryLabel = "Stream volume tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan stream: media, ring, alarm, atau call."),
            )
        }
        val action = actionRaw.trim().lowercase()
        var err: Throwable? = null
        val ok = runCatching {
            when (action) {
                "up" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "down" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "mute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "unmute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                "set" -> {
                    val targetPct = (percent ?: 50).coerceIn(0, 100)
                    val maxVol = am.getStreamMaxVolume(stream).coerceAtLeast(1)
                    val targetIdx = ((targetPct / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                    am.setStreamVolume(stream, targetIdx, AudioManager.FLAG_SHOW_UI)
                }
                else -> return LiveActionExecutionResult(
                    summaryLabel = "Aksi volume tidak valid",
                    responseJson = JSONObject().put("ok", false).put("error", "Gunakan action: up, down, mute, unmute, atau set."),
                )
            }
            true
        }.onFailure { err = it }.getOrDefault(false)

        val currentPct = streamPercent(am, stream)
        return LiveActionExecutionResult(
            summaryLabel = if (ok) "Volume $streamName $currentPct%" else "Gagal atur volume",
            responseJson = JSONObject()
                .put("ok", ok)
                .put("stream", streamName)
                .put("action", action)
                .put("volumePercent", currentPct)
                .apply {
                    if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem menolak mengubah volume $streamName.")
                },
        )
    }

    fun setFlashlight(context: Context?, enabled: Boolean): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Senter gagal")
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return LiveActionExecutionResult(
                summaryLabel = "Kamera tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "Layanan kamera/senter tidak tersedia."),
            )
        val torchId = runCatching {
            cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facingBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && facingBack
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull() ?: return LiveActionExecutionResult(
            summaryLabel = "Tidak ada lampu flash",
            responseJson = JSONObject().put("ok", false).put("error", "Perangkat ini tidak memiliki lampu flash/senter."),
        )

        val ok = runCatching {
            cm.setTorchMode(torchId, enabled)
            true
        }.getOrDefault(false)
        return LiveActionExecutionResult(
            summaryLabel = if (ok) {
                if (enabled) "Senter dinyalakan" else "Senter dimatikan"
            } else {
                "Gagal mengatur senter"
            },
            responseJson = JSONObject()
                .put("ok", ok)
                .put("enabled", enabled)
                .apply { if (!ok) put("error", "Sistem menolak akses lampu senter (mungkin kamera sedang dipakai).") },
        )
    }

    fun clipboardAction(context: Context?, actionRaw: String, text: String): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Clipboard gagal")
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return LiveActionExecutionResult(
                summaryLabel = "Clipboard tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "ClipboardManager tidak tersedia."),
            )
        return when (actionRaw.trim().lowercase()) {
            "read", "get" -> {
                val content = runCatching {
                    cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                }.getOrDefault("")
                LiveActionExecutionResult(
                    summaryLabel = "Baca clipboard",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("text", content.take(500))
                        .put("isEmpty", content.isEmpty())
                        .apply {
                            if (content.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                put(
                                    "note",
                                    "Clipboard kosong atau disembunyikan Android 10+ karena aplikasi tidak sedang fokus di layar depan.",
                                )
                            }
                        },
                )
            }
            "write", "set", "copy" -> {
                var err: Throwable? = null
                val ok = runCatching {
                    cm.setPrimaryClip(ClipData.newPlainText("adam_live", text))
                    true
                }.onFailure { err = it }.getOrDefault(false)
                LiveActionExecutionResult(
                    summaryLabel = if (ok) "Salin ke clipboard" else "Gagal salin",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .put("length", text.length)
                        .apply {
                            if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem gagal menyalin teks ke clipboard.")
                        },
                )
            }
            "clear" -> {
                var err: Throwable? = null
                val ok = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        cm.clearPrimaryClip()
                    } else {
                        cm.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                    true
                }.onFailure { err = it }.getOrDefault(false)
                LiveActionExecutionResult(
                    summaryLabel = if (ok) "Bersihkan clipboard" else "Gagal bersihkan clipboard",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .apply {
                            if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem gagal membersihkan clipboard.")
                        },
                )
            }
            else -> LiveActionExecutionResult(
                summaryLabel = "Aksi clipboard tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan action: read, write, atau clear."),
            )
        }
    }

    fun setRingerMode(context: Context?, modeRaw: String): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Mode dering gagal")
        val mode = modeRaw.trim().lowercase()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return LiveActionExecutionResult(
                summaryLabel = "AudioManager tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "AudioManager tidak tersedia."),
            )
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val hasDndPolicy = nm?.isNotificationPolicyAccessGranted == true

        return when (mode) {
            "normal", "ring", "suara" -> {
                var err: Throwable? = null
                val ok = runCatching {
                    if (hasDndPolicy) {
                        nm?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    true
                }.onFailure { err = it }.getOrDefault(false)
                LiveActionExecutionResult(
                    summaryLabel = if (ok) "Mode dering: Normal" else "Gagal atur dering",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .put("mode", "normal")
                        .apply {
                            if (!ok) {
                                if (!hasDndPolicy && err is SecurityException) {
                                    put("permissionMissing", "ACCESS_NOTIFICATION_POLICY")
                                    put("error", "Keluar dari mode silent/DND butuh izin Akses Jangan Ganggu di Pengaturan Live (open_settings page='dnd').")
                                } else {
                                    put("error", err?.message?.ifBlank { null } ?: "Sistem menolak mengubah mode dering ke normal.")
                                }
                            }
                        },
                )
            }
            "vibrate", "getar" -> {
                var err: Throwable? = null
                val ok = runCatching {
                    if (hasDndPolicy) {
                        nm?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    true
                }.onFailure { err = it }.getOrDefault(false)
                LiveActionExecutionResult(
                    summaryLabel = if (ok) "Mode dering: Getar" else "Gagal atur getar",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .put("mode", "vibrate")
                        .apply {
                            if (!ok) {
                                if (!hasDndPolicy && err is SecurityException) {
                                    put("permissionMissing", "ACCESS_NOTIFICATION_POLICY")
                                    put("error", "Mengubah dari mode silent/DND ke getar butuh izin Akses Jangan Ganggu (open_settings page='dnd').")
                                } else {
                                    put("error", err?.message?.ifBlank { null } ?: "Sistem menolak mengubah mode dering ke getar.")
                                }
                            }
                        },
                )
            }
            "silent", "senyap", "mute" -> {
                if (!hasDndPolicy) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Butuh izin Jangan Ganggu",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("permissionMissing", "ACCESS_NOTIFICATION_POLICY")
                            .put("error", "Mode silent/DND butuh izin Akses Jangan Ganggu di Pengaturan Live -> Panca Indera."),
                    )
                }
                var err: Throwable? = null
                val ok = runCatching {
                    am.ringerMode = AudioManager.RINGER_MODE_SILENT
                    true
                }.onFailure { err = it }.getOrDefault(false)
                LiveActionExecutionResult(
                    summaryLabel = if (ok) "Mode dering: Senyap" else "Gagal mode senyap",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .put("mode", "silent")
                        .apply {
                            if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem menolak mengubah mode dering ke senyap.")
                        },
                )
            }
            "dnd", "jangan_ganggu", "do_not_disturb" -> {
                if (!hasDndPolicy || nm == null) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Butuh izin Jangan Ganggu",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("permissionMissing", "ACCESS_NOTIFICATION_POLICY")
                            .put("error", "Mode DND butuh izin Akses Jangan Ganggu di Pengaturan Live."),
                    )
                }
                var err: Throwable? = null
                val ok = runCatching {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    true
                }.onFailure { err = it }.getOrDefault(false)
                LiveActionExecutionResult(
                    summaryLabel = if (ok) "Mode Jangan Ganggu aktif" else "Gagal atur DND",
                    responseJson = JSONObject()
                        .put("ok", ok)
                        .put("mode", "dnd")
                        .apply {
                            if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem menolak mengaktifkan mode Jangan Ganggu.")
                        },
                )
            }
            else -> LiveActionExecutionResult(
                summaryLabel = "Mode dering tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan mode: normal, vibrate, silent, atau dnd."),
            )
        }
    }

    @Volatile
    internal var writeSettingsGrantedProvider: (Context) -> Boolean = { Settings.System.canWrite(it) }

    fun setBrightness(context: Context?, percent: Int?, auto: Boolean?): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Kecerahan gagal")
        if (!writeSettingsGrantedProvider(ctx)) {
            return LiveActionExecutionResult(
                summaryLabel = "Butuh izin Ubah Pengaturan",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", "WRITE_SETTINGS")
                    .put("error", "Izin Ubah Pengaturan Sistem (WRITE_SETTINGS) belum diberikan. Aktifkan di Pengaturan Live atau gunakan open_settings(page='display')."),
            )
        }
        val cr = ctx.contentResolver
        var err: Throwable? = null
        val ok = runCatching {
            if (auto != null) {
                Settings.System.putInt(
                    cr,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (auto) {
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    } else {
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    },
                )
            }
            if (percent != null) {
                if (auto == null) {
                    Settings.System.putInt(
                        cr,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                    )
                }
                val clamped = percent.coerceIn(5, 100)
                val raw = ((clamped / 100f) * 255f).roundToInt().coerceIn(5, 255)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, raw)
            }
            true
        }.onFailure { err = it }.getOrDefault(false)
        val currentPct: Int? = runCatching {
            val raw = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS)
            ((raw / 255f) * 100f).roundToInt().coerceIn(0, 100)
        }.getOrNull()
        return LiveActionExecutionResult(
            summaryLabel = if (ok) {
                if (auto == true && percent == null) "Kecerahan Otomatis" else "Kecerahan ${currentPct ?: percent ?: 0}%"
            } else {
                "Gagal atur kecerahan"
            },
            responseJson = JSONObject()
                .put("ok", ok)
                .apply {
                    if (currentPct != null) put("brightnessPercent", currentPct)
                    if (auto != null) put("auto", auto)
                    if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem menolak mengubah kecerahan layar.")
                },
        )
    }

    fun vibratePattern(context: Context?, patternRaw: String): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Getar gagal")
        val pattern = patternRaw.trim().lowercase().ifBlank { "short" }
        val timings = when (pattern) {
            "short", "tick" -> longArrayOf(0L, 90L)
            "double", "ping" -> longArrayOf(0L, 80L, 80L, 100L)
            "alert", "urgent" -> longArrayOf(0L, 180L, 90L, 180L, 90L, 260L)
            "sos" -> longArrayOf(0L, 90L, 70L, 90L, 70L, 90L, 160L, 260L, 70L, 260L, 70L, 260L)
            else -> return LiveActionExecutionResult(
                summaryLabel = "Pola getar tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan pattern: short, double, alert, atau sos."),
            )
        }
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator == null || !vibrator.hasVibrator()) {
            return LiveActionExecutionResult(
                summaryLabel = "Motor getar tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "Perangkat tidak memiliki motor getar."),
            )
        }
        var err: Throwable? = null
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(timings, -1)
            }
            true
        }.onFailure { err = it }.getOrDefault(false)
        return LiveActionExecutionResult(
            summaryLabel = if (ok) "Getar ($pattern)" else "Gagal menggetarkan HP",
            responseJson = JSONObject()
                .put("ok", ok)
                .put("pattern", pattern)
                .apply {
                    if (!ok) put("error", err?.message?.ifBlank { null } ?: "Sistem menolak menjalankan pola getar '$pattern'.")
                },
        )
    }

    fun openQuickPanel(context: Context?, panelRaw: String): LiveActionExecutionResult {
        val ctx = context ?: return missingContext("Panel cepat gagal")
        val panel = panelRaw.trim().lowercase().ifBlank { "internet" }
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when (panel) {
                "wifi", "wi-fi" -> Settings.Panel.ACTION_WIFI
                "internet", "data", "network" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                "volume", "sound", "audio" -> Settings.Panel.ACTION_VOLUME
                "nfc" -> Settings.Panel.ACTION_NFC
                else -> return LiveActionExecutionResult(
                    summaryLabel = "Panel tidak valid",
                    responseJson = JSONObject().put("ok", false).put("error", "Gunakan panel: wifi, internet, volume, atau nfc."),
                )
            }
        } else {
            resolveSettingsAction(panel) ?: Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "panel $panel")
        val fgPkg = if (launchResult.ok) {
            LiveDeviceControlBridge.activeService?.getCurrentForegroundPackage().orEmpty()
        } else {
            ""
        }
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Buka panel $panel" else "Gagal buka panel $panel",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("panel", panel)
                .put("taskState", if (launchResult.ok) "OPENED_SCREEN" else "FAILED")
                .apply {
                    if (fgPkg.isNotBlank()) put("foregroundPackage", fgPkg)
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Sistem menolak membuka panel '$panel'." })
                },
        )
    }

    private fun streamPercent(am: AudioManager, stream: Int): Int {
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val cur = am.getStreamVolume(stream).coerceIn(0, max)
        return ((cur.toFloat() / max.toFloat()) * 100f).roundToInt()
    }

    private fun missingContext(label: String) = LiveActionExecutionResult(
        summaryLabel = label,
        responseJson = JSONObject().put("ok", false).put("error", "Context Android tidak tersedia."),
    )

    fun resolveSettingsAction(pageRaw: String): String? {
        return when (pageRaw.trim().lowercase().ifBlank { "main" }) {
            "main", "settings", "pengaturan" -> Settings.ACTION_SETTINGS
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "layar", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "audio", "suara", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "baterai" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "apps", "applications", "aplikasi" -> Settings.ACTION_APPLICATION_SETTINGS
            "app_info", "info_aplikasi", "app_details" -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            "notifications", "notif", "notifikasi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
            } else {
                Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
            }
            "notification_access", "notification_listener", "akses_notifikasi", "notif_access", "baca_notifikasi" ->
                Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            "dnd", "jangan_ganggu", "do_not_disturb", "notification_policy" ->
                Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
            "write_settings", "modify_settings", "ubah_pengaturan" ->
                Settings.ACTION_MANAGE_WRITE_SETTINGS
            "security", "keamanan" -> Settings.ACTION_SECURITY_SETTINGS
            "privacy", "privasi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.ACTION_PRIVACY_SETTINGS
            } else {
                Settings.ACTION_SECURITY_SETTINGS
            }
            "accessibility", "aksesibilitas" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "location", "gps", "lokasi" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "airplane", "flight" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "date", "time", "tanggal", "waktu" -> Settings.ACTION_DATE_SETTINGS
            "storage", "penyimpanan" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "network", "data", "seluler" -> Settings.ACTION_WIRELESS_SETTINGS
            "language", "bahasa", "locale" -> Settings.ACTION_LOCALE_SETTINGS
            "keyboard", "input", "ime" -> Settings.ACTION_INPUT_METHOD_SETTINGS
            "developer", "dev", "pengembang" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            else -> null
        }
    }

    fun sanitizePhoneNumber(raw: String): String? {
        val cleaned = raw.trim().replace(Regex("""[\s\-().]"""), "")
        if (cleaned.isEmpty()) return null
        val valid = cleaned.matches(Regex("""^\+?[0-9*#]{3,20}$"""))
        return if (valid) cleaned else null
    }

    private val PACKAGE_NAME_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")
}
