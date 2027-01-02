package com.adamstudio.workspace.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.MainActivity
import com.adamstudio.workspace.R

class AgentForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_STREAM_FROM_NOTIF -> {
                stopStreamHandler?.invoke()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            else -> {
                val title = sanitizeNotifTitle(intent?.getStringExtra(EXTRA_TITLE))
                val detail = sanitizeNotifDetail(intent?.getStringExtra(EXTRA_DETAIL))
                ensureChannel(this)
                val notification = buildNotification(title, detail)
                if (isForegroundActive && activeInstance === this) {
                    val nm = getSystemService(NotificationManager::class.java)
                    if (nm != null) {
                        val notified = runCatching {
                            nm.notify(NOTIFICATION_ID, notification)
                            lastNotifTitle = title
                            lastNotifDetail = detail
                            true
                        }.getOrDefault(false)
                        if (notified) return START_NOT_STICKY
                    }
                }
                val started = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    true
                }.getOrDefault(false)
                if (started) {
                    activeInstance = this
                    isForegroundActive = true
                    lastNotifTitle = title
                    lastNotifDetail = detail
                } else {
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
                        event = "fgs_start_fail",
                        message = "AgentForegroundService gagal masuk foreground mode.",
                    )
                    clearActiveState()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
            event = "fgs_timeout",
            message = "AgentForegroundService mencapai batas waktu sistem (type=$fgsType).",
            details = mapOf("fgsType" to fgsType.toString()),
        )
        runCatching { stopStreamHandler?.invoke() }
        stopForegroundCompat()
        stopSelf(startId)
    }

    override fun onDestroy() {
        stopForegroundCompat()
        clearActiveState()
        super.onDestroy()
    }

    private fun clearActiveState() {
        if (activeInstance === this) activeInstance = null
        isForegroundActive = false
        lastNotifTitle = null
        lastNotifDetail = null
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        clearActiveState()
    }

    private fun updateNotificationInPlace(title: String, detail: String): Boolean {
        if (!isForegroundActive || activeInstance !== this) return false
        if (lastNotifTitle == title && lastNotifDetail == detail) return true
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        ensureChannel(this)
        val notification = buildNotification(title, detail)
        return runCatching {
            nm.notify(NOTIFICATION_ID, notification)
            lastNotifTitle = title
            lastNotifDetail = detail
            true
        }.getOrDefault(false)
    }

    private fun buildNotification(title: String, detail: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            1001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, AgentForegroundService::class.java).apply {
            action = ACTION_STOP_STREAM_FROM_NOTIF
        }
        val stopPending = PendingIntent.getService(
            this,
            1002,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(0, 0, true)
            .setContentIntent(openPending)
            .addAction(0, "Hentikan", stopPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "adam_agent_sync_channel"
        const val NOTIFICATION_ID = 4107
        private const val ACTION_START_OR_UPDATE = "com.adamstudio.workspace.action.START_OR_UPDATE"
        private const val ACTION_STOP_SERVICE = "com.adamstudio.workspace.action.STOP_SERVICE"
        private const val ACTION_STOP_STREAM_FROM_NOTIF = "com.adamstudio.workspace.action.STOP_STREAM"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_DETAIL = "extra_detail"
        internal const val MAX_NOTIF_TITLE_CHARS = 80
        internal const val MAX_NOTIF_DETAIL_CHARS = 140
        private const val DEFAULT_TITLE = "Adam Studio Agent Berjalan"
        private const val DEFAULT_DETAIL = "Menyinkronkan respons & file workspace ke database lokal…"

        @Volatile
        var stopStreamHandler: (() -> Unit)? = null

        @Volatile
        private var activeInstance: AgentForegroundService? = null

        @Volatile
        private var isForegroundActive: Boolean = false

        @Volatile
        private var lastNotifTitle: String? = null

        @Volatile
        private var lastNotifDetail: String? = null

        internal fun sanitizeNotifTitle(raw: String?): String =
            raw?.replace('\n', ' ')?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_NOTIF_TITLE_CHARS)
                ?: DEFAULT_TITLE

        internal fun sanitizeNotifDetail(raw: String?): String =
            raw?.replace('\n', ' ')?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_NOTIF_DETAIL_CHARS)
                ?: DEFAULT_DETAIL

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Proses AI & Sinkronisasi Workspace",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Menjaga proses AI dan checkpoint workspace tetap berjalan saat aplikasi di-minimize."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }

        fun startOrUpdate(context: Context, title: String, detail: String) {
            val safeTitle = sanitizeNotifTitle(title)
            val safeDetail = sanitizeNotifDetail(detail)
            val running = activeInstance
            if (running != null && running.updateNotificationInPlace(safeTitle, safeDetail)) {
                return
            }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AgentForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, safeTitle)
                putExtra(EXTRA_DETAIL, safeDetail)
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        fun stop(context: Context) {
            activeInstance?.stopForegroundCompat()
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, AgentForegroundService::class.java))
            }
        }
    }
}
