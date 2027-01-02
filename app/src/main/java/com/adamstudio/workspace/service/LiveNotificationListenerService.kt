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
import com.adamstudio.workspace.data.local.UniversalTracker
import com.adamstudio.workspace.data.model.LiveNotificationSnapshot
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class NotificationListenerStatus {
    DISABLED,
    ENABLED_BUT_DISCONNECTED,
    CONNECTED,
}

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

    private const val MAX_SNAPSHOT_CACHE_SIZE = 120
    private const val REBIND_COOLDOWN_MS = 2_000L
    private val lastRebindAttemptMs = AtomicLong(0L)

    @Volatile
    internal var requestRebindRunner: ((ComponentName) -> Unit)? = null

    private val snapshotCache = ConcurrentHashMap<String, LiveNotificationSnapshot>()

    internal fun attach(service: LiveNotificationListenerService?) {
        activeService = service
        _isConnected.value = service != null
        if (service != null) {
            lastRebindAttemptMs.set(0L)
            refreshCacheFromService(service)
        }
    }

    internal fun onPosted(sbn: StatusBarNotification, context: Context) {
        val snap = toSnapshot(sbn, context) ?: return
        if (LivePrivacyGuard.isSensitivePackage(snap.packageName)) {
            snapshotCache.remove(snap.key)
            return
        }
        snapshotCache[snap.key] = snap
        trimSnapshotCacheIfNeeded()
        _incomingNotifications.tryEmit(snap)
    }

    internal fun onRemoved(key: String?) {
        if (!key.isNullOrBlank()) {
            snapshotCache.remove(key)
        }
    }

    internal fun clearSnapshotCache() {
        snapshotCache.clear()
    }

    private fun trimSnapshotCacheIfNeeded() {
        if (snapshotCache.size <= MAX_SNAPSHOT_CACHE_SIZE) return
        val keysToDrop = snapshotCache.entries
            .sortedBy { it.value.postedAt }
            .take((snapshotCache.size - MAX_SNAPSHOT_CACHE_SIZE).coerceAtLeast(1))
            .map { it.key }
        keysToDrop.forEach { snapshotCache.remove(it) }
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

    fun getListenerStatus(context: Context): NotificationListenerStatus = when {
        activeService != null -> NotificationListenerStatus.CONNECTED
        isNotificationListenerEnabled(context) -> NotificationListenerStatus.ENABLED_BUT_DISCONNECTED
        else -> NotificationListenerStatus.DISABLED
    }

    fun requestRebindIfEnabled(context: Context, force: Boolean = false): Boolean {
        if (activeService != null) return false
        if (!isNotificationListenerEnabled(context)) return false
        val now = System.currentTimeMillis()
        val prev = lastRebindAttemptMs.get()
        if (!force && prev > 0L && now - prev < REBIND_COOLDOWN_MS) {
            return false
        }
        if (!lastRebindAttemptMs.compareAndSet(prev, now)) {
            return false
        }
        val component = ComponentName(context.packageName, LiveNotificationListenerService::class.java.name)
        val ok = runCatching {
            val runner = requestRebindRunner
            if (runner != null) {
                runner(component)
            } else {
                NotificationListenerService.requestRebind(component)
            }
            true
        }.getOrDefault(false)
        if (ok) {
            UniversalTracker.shared.info(
                feature = TrackerFeature.LIVE,
                event = "notif_listener_rebind_requested",
                message = "Meminta Android menyambung ulang layanan Akses Notifikasi.",
                details = mapOf("force" to force.toString()),
            )
        } else {
            UniversalTracker.shared.warn(
                feature = TrackerFeature.LIVE,
                event = "notif_listener_rebind_failed",
                message = "Gagal meminta Android menyambung ulang layanan Akses Notifikasi.",
            )
        }
        return ok
    }

    fun ensureBoundStatus(context: Context): NotificationListenerStatus {
        val status = getListenerStatus(context)
        if (status == NotificationListenerStatus.ENABLED_BUT_DISCONNECTED) {
            requestRebindIfEnabled(context)
        }
        return status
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
            .filter { !LivePrivacyGuard.isSensitivePackage(it.packageName) }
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

    fun replyToNotification(
        key: String,
        message: String,
        context: Context? = null,
    ): LiveActionExecutionResult {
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
        val service = activeService ?: return serviceNotConnectedResult("Balas notifikasi gagal", context)
        return service.sendInlineReply(cleanKey, cleanMsg)
    }

    fun dismissNotification(
        keyOrAll: String,
        context: Context? = null,
    ): LiveActionExecutionResult {
        val target = keyOrAll.trim()
        if (target.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Hapus notifikasi gagal",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Isi notification_key atau 'all' untuk menghapus notifikasi."),
            )
        }
        val service = activeService ?: return serviceNotConnectedResult("Hapus notifikasi gagal", context)
        return service.dismissByTarget(target)
    }

    internal fun setSnapshotForTesting(snapshots: List<LiveNotificationSnapshot>) {
        snapshotCache.clear()
        snapshots.forEach { snapshotCache[it.key] = it }
    }

    internal fun resetTestingState() {
        snapshotCache.clear()
        lastRebindAttemptMs.set(0L)
        requestRebindRunner = null
        activeService = null
        _isConnected.value = false
    }

    internal fun emitIncomingForTesting(snapshot: LiveNotificationSnapshot) {
        snapshotCache[snapshot.key] = snapshot
        trimSnapshotCacheIfNeeded()
        _incomingNotifications.tryEmit(snapshot)
    }

    internal fun serviceNotConnectedResult(
        label: String,
        context: Context? = null,
    ): LiveActionExecutionResult {
        val listenerLabel = runCatching {
            context?.getString(R.string.live_notification_listener_label)
        }.getOrNull().takeIf { !it.isNullOrBlank() }
            ?: "${LiveConfigRegistry.appName} · ${LiveConfigRegistry.assistantName} Notifikasi"
        val status = context?.let { getListenerStatus(it) } ?: NotificationListenerStatus.DISABLED
        val rebindRequested = if (status == NotificationListenerStatus.ENABLED_BUT_DISCONNECTED && context != null) {
            requestRebindIfEnabled(context)
        } else {
            false
        }
        val errorMsg = if (status == NotificationListenerStatus.ENABLED_BUT_DISCONNECTED) {
            "Izin Akses Notifikasi ('$listenerLabel') sudah aktif di Android, tetapi layanan sedang terputus oleh sistem. Aplikasi sedang mencoba menyambung ulang; coba lagi beberapa detik atau matikan-hidupkan ulang Akses Notifikasi di Pengaturan Android."
        } else {
            "Akses Notifikasi ('$listenerLabel') belum aktif. Aktifkan di Pengaturan Live -> Akses Notifikasi (atau open_settings page='notification_access')."
        }
        return LiveActionExecutionResult(
            summaryLabel = if (status == NotificationListenerStatus.ENABLED_BUT_DISCONNECTED) {
                "Layanan notifikasi terputus"
            } else {
                label
            },
            responseJson = JSONObject()
                .put("ok", false)
                .put("listenerStatus", status.name)
                .put("rebindRequested", rebindRequested)
                .apply {
                    if (status == NotificationListenerStatus.DISABLED) {
                        put("permissionMissing", "NOTIFICATION_LISTENER")
                    }
                }
                .put("error", errorMsg),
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
            if (LivePrivacyGuard.isSensitivePackage(snap.packageName)) continue
            seen.add(snap.key)
            snapshotCache[snap.key] = snap
        }
        snapshotCache.keys.retainAll(seen)
        trimSnapshotCacheIfNeeded()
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
        UniversalTracker.shared.info(
            feature = TrackerFeature.LIVE,
            event = "notif_listener_connected",
            message = "Layanan Akses Notifikasi terhubung dengan Android.",
        )
    }

    override fun onListenerDisconnected() {
        LiveNotificationBridge.attach(null)
        UniversalTracker.shared.warn(
            feature = TrackerFeature.LIVE,
            event = "notif_listener_disconnected",
            message = "Layanan Akses Notifikasi terputus oleh sistem Android.",
        )
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (LiveNotificationBridge.activeService === this) {
            LiveNotificationBridge.attach(null)
            UniversalTracker.shared.warn(
                feature = TrackerFeature.LIVE,
                event = "notif_listener_destroyed",
                message = "Layanan Akses Notifikasi dihentikan oleh sistem.",
            )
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
        if (LivePrivacyGuard.isSensitivePackage(sbn.packageName.orEmpty())) {
            return LiveActionExecutionResult(
                summaryLabel = "Balasan diblokir (privasi)",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("blockedByPrivacy", true)
                    .put("error", "Balas cepat untuk notifikasi aplikasi sensitif (${sbn.packageName}) diblokir demi privasi."),
            )
        }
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
                if (LivePrivacyGuard.isSensitivePackage(sbn.packageName.orEmpty())) continue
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
        return dismissSingleFromList(target, active) { key ->
            cancelNotification(key)
            LiveNotificationBridge.onRemoved(key)
        }
    }

    internal fun dismissSingleFromList(
        target: String,
        active: Array<out StatusBarNotification?>,
        cancelFn: (String) -> Unit,
    ): LiveActionExecutionResult {
        val sbn = active.firstOrNull { it?.key == target }
            ?: return LiveActionExecutionResult(
                summaryLabel = "Notifikasi tidak ditemukan",
                responseJson = JSONObject().put("ok", false).put("error", "Notifikasi '$target' tidak ditemukan."),
            )
        if (LivePrivacyGuard.isSensitivePackage(sbn.packageName.orEmpty())) {
            return LiveActionExecutionResult(
                summaryLabel = "Notifikasi sensitif dilindungi",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Notifikasi dari aplikasi sensitif/OTP tidak diizinkan untuk ditutup otomatis."),
            )
        }
        if (!sbn.isClearable) {
            return LiveActionExecutionResult(
                summaryLabel = "Notifikasi permanen",
                responseJson = JSONObject().put("ok", false).put("error", "Notifikasi ongoing/permanen tidak dapat dihapus sistem."),
            )
        }
        val ok = runCatching {
            cancelFn(sbn.key)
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
