package com.adamstudio.workspace.service

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveNotificationSnapshot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process bridge for [LiveNotificationListenerService] so Comms Sentinel tools and
 * proactive Live alerts can inspect, reply to, and dismiss notifications without coupling
 * directly to Android's bound service lifecycle.
 */
object LiveNotificationBridge {
    @Volatile
    internal var activeService: LiveNotificationListenerService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _incomingNotifications = MutableSharedFlow<LiveNotificationSnapshot>(extraBufferCapacity = 32)
    val incomingNotifications: SharedFlow<LiveNotificationSnapshot> = _incomingNotifications.asSharedFlow()

    private val snapshotCache = ConcurrentHashMap<String, LiveNotificationSnapshot>()

    internal fun attach(service: LiveNotificationListenerService?) {
        activeService = service
        _isConnected.value = service != null
        if (service != null) {
            refreshCacheFromService(service)
        }
    }

    internal fun onPosted(sbn: StatusBarNotification, context: Context) {
        val snap = toSnapshot(sbn, context) ?: return
        snapshotCache[snap.key] = snap
        _incomingNotifications.tryEmit(snap)
    }

    internal fun onRemoved(key: String?) {
        if (!key.isNullOrBlank()) {
            snapshotCache.remove(key)
        }
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        return runCatching {
            val expected = ComponentName(context.packageName, LiveNotificationListenerService::class.java.name)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ).orEmpty()
            LiveDeviceControlBridge.matchesEnabledServicesString(enabled, expected)
        }.getOrDefault(false)
    }

    fun buildNotificationListenerSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun getActiveNotifications(
        context: Context?,
        packageFilter: String = "",
        limit: Int = 20,
    ): List<LiveNotificationSnapshot> {
        val service = activeService
        if (service != null && context != null) {
            refreshCacheFromService(service, context)
        }
        val filter = packageFilter.trim().lowercase()
        val ownPkg = context?.packageName.orEmpty()
        return snapshotCache.values
            .asSequence()
            .filter { ownPkg.isBlank() || !it.packageName.equals(ownPkg, ignoreCase = true) }
            .filter {
                filter.isEmpty() ||
                    it.packageName.lowercase().contains(filter) ||
                    it.appLabel.lowercase().contains(filter) ||
                    it.title.lowercase().contains(filter)
            }
            .sortedByDescending { it.postedAt }
            .take(limit.coerceIn(1, 50))
            .toList()
    }

    fun replyToNotification(key: String, message: String): LiveActionExecutionResult {
        val cleanKey = key.trim()
        val cleanMsg = message.trim()
        if (cleanKey.isEmpty() || cleanMsg.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Balas notifikasi gagal",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Parameter notification_key dan message wajib diisi."),
            )
        }
        val service = activeService ?: return serviceNotConnectedResult("Balas notifikasi gagal")
        return service.sendInlineReply(cleanKey, cleanMsg)
    }

    fun dismissNotification(keyOrAll: String): LiveActionExecutionResult {
        val target = keyOrAll.trim()
        if (target.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Hapus notifikasi gagal",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Isi notification_key atau 'all' untuk menghapus notifikasi."),
            )
        }
        val service = activeService ?: return serviceNotConnectedResult("Hapus notifikasi gagal")
        return service.dismissByTarget(target)
    }

    internal fun setSnapshotForTesting(snapshots: List<LiveNotificationSnapshot>) {
        snapshotCache.clear()
        snapshots.forEach { snapshotCache[it.key] = it }
    }

    internal fun emitIncomingForTesting(snapshot: LiveNotificationSnapshot) {
        snapshotCache[snapshot.key] = snapshot
        _incomingNotifications.tryEmit(snapshot)
    }

    private fun serviceNotConnectedResult(label: String): LiveActionExecutionResult {
        val listenerLabel = runCatching {
            activeService?.getString(R.string.live_notification_listener_label)
        }.getOrNull().takeIf { !it.isNullOrBlank() }
            ?: "${LiveConfigRegistry.appName} · ${LiveConfigRegistry.assistantName} Notifikasi"
        return LiveActionExecutionResult(
            summaryLabel = label,
            responseJson = JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Akses Notifikasi ('$listenerLabel') belum aktif. Aktifkan di Pengaturan Live -> Akses Notifikasi.",
                ),
        )
    }

    private fun refreshCacheFromService(
        service: LiveNotificationListenerService,
        context: Context = service,
    ) {
        val active = runCatching { service.activeNotifications }.getOrNull() ?: return
        val seen = HashSet<String>(active.size * 2)
        for (sbn in active) {
            val snap = toSnapshot(sbn, context) ?: continue
            seen.add(snap.key)
            snapshotCache[snap.key] = snap
        }
        snapshotCache.keys.retainAll(seen)
    }

    internal fun toSnapshot(sbn: StatusBarNotification, context: Context): LiveNotificationSnapshot? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val text = bigText.ifBlank { plainText }
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return null

        val pkg = sbn.packageName.orEmpty()
        val appLabel = runCatching {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(appInfo)?.toString()?.trim().orEmpty()
        }.getOrDefault("").ifBlank { pkg.substringAfterLast('.') }

        val canReply = findReplyAction(notification) != null
        return LiveNotificationSnapshot(
            key = sbn.key,
            packageName = pkg,
            appLabel = appLabel,
            title = title.take(120),
            text = text.take(400),
            subText = subText.take(120),
            category = notification.category.orEmpty(),
            postedAt = sbn.postTime,
            isOngoing = sbn.isOngoing,
            canReply = canReply,
            isClearable = sbn.isClearable,
        )
    }

    internal fun findReplyAction(notification: Notification): Pair<NotificationCompat.Action, RemoteInput>? {
        val count = NotificationCompat.getActionCount(notification)
        for (i in 0 until count) {
            val action = NotificationCompat.getAction(notification, i) ?: continue
            val inputs = action.remoteInputs ?: continue
            val textInput = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.firstOrNull()
            if (textInput != null && action.actionIntent != null) {
                return action to textInput
            }
        }
        return null
    }
}

class LiveNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        LiveNotificationBridge.attach(this)
    }

    override fun onListenerDisconnected() {
        LiveNotificationBridge.attach(null)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (LiveNotificationBridge.activeService === this) {
            LiveNotificationBridge.attach(null)
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) {
            LiveNotificationBridge.onPosted(sbn, applicationContext)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        LiveNotificationBridge.onRemoved(sbn?.key)
    }

    fun sendInlineReply(targetKey: String, replyMessage: String): LiveActionExecutionResult {
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val sbn = active.firstOrNull { it.key == targetKey }
            ?: return LiveActionExecutionResult(
                summaryLabel = "Notifikasi tidak ditemukan",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Notifikasi '$targetKey' sudah ditutup atau tidak ditemukan."),
            )
        val notification = sbn.notification
            ?: return LiveActionExecutionResult(
                summaryLabel = "Notifikasi kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Payload notifikasi tidak tersedia."),
            )
        val (action, remoteInput) = LiveNotificationBridge.findReplyAction(notification)
            ?: return LiveActionExecutionResult(
                summaryLabel = "Tidak mendukung balas cepat",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Notifikasi ini tidak memiliki kolom balas cepat (RemoteInput). Buka aplikasinya dengan open_app untuk membalas."),
            )

        val replyIntent = Intent()
        val bundle = Bundle().apply {
            putCharSequence(remoteInput.resultKey, replyMessage)
        }
        RemoteInput.addResultsToIntent(arrayOf(remoteInput), replyIntent, bundle)

        val sentOk = runCatching {
            val pi: PendingIntent? = action.actionIntent
            pi?.send(applicationContext, 0, replyIntent)
            pi != null
        }.getOrDefault(false)

        val snap = LiveNotificationBridge.toSnapshot(sbn, applicationContext)
        return LiveActionExecutionResult(
            summaryLabel = if (sentOk) "Balas ${snap?.title?.ifBlank { snap.appLabel } ?: "notifikasi"}" else "Gagal membalas notifikasi",
            responseJson = JSONObject()
                .put("ok", sentOk)
                .put("key", targetKey)
                .put("appLabel", snap?.appLabel.orEmpty())
                .put("recipient", snap?.title.orEmpty())
                .put("messageLength", replyMessage.length)
                .apply {
                    if (!sentOk) put("error", "PendingIntent gagal mengirim balasan cepat.")
                },
        )
    }

    fun dismissByTarget(target: String): LiveActionExecutionResult {
        if (target.equals("all", ignoreCase = true)) {
            val active = runCatching { activeNotifications }.getOrNull().orEmpty()
            var cleared = 0
            for (sbn in active) {
                if (sbn.packageName.equals(packageName, ignoreCase = true)) continue
                if (!sbn.isClearable || sbn.isOngoing) continue
                runCatching {
                    cancelNotification(sbn.key)
                    LiveNotificationBridge.onRemoved(sbn.key)
                    cleared += 1
                }
            }
            return LiveActionExecutionResult(
                summaryLabel = "Bersihkan $cleared notifikasi",
                responseJson = JSONObject()
                    .put("ok", true)
                    .put("clearedCount", cleared),
            )
        }
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val sbn = active.firstOrNull { it.key == target }
            ?: return LiveActionExecutionResult(
                summaryLabel = "Notifikasi tidak ditemukan",
                responseJson = JSONObject().put("ok", false).put("error", "Notifikasi '$target' tidak ditemukan."),
            )
        if (!sbn.isClearable) {
            return LiveActionExecutionResult(
                summaryLabel = "Notifikasi permanen",
                responseJson = JSONObject().put("ok", false).put("error", "Notifikasi ongoing/permanen tidak dapat dihapus sistem."),
            )
        }
        val ok = runCatching {
            cancelNotification(sbn.key)
            LiveNotificationBridge.onRemoved(sbn.key)
            true
        }.getOrDefault(false)
        return LiveActionExecutionResult(
            summaryLabel = if (ok) "Tutup notifikasi" else "Gagal menutup notifikasi",
            responseJson = JSONObject()
                .put("ok", ok)
                .put("key", target)
                .apply { if (!ok) put("error", "Sistem gagal menutup notifikasi.") },
        )
    }
}
