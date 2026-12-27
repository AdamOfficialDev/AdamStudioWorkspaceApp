package com.adamstudio.workspace.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.MainActivity
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.LiveModelCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * In-process state bridge between [LiveScreenShareService] and [com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator].
 */
object LiveScreenShareBridge {
    private val _isScreenSharing = MutableStateFlow(false)
    val isScreenSharing: StateFlow<Boolean> = _isScreenSharing.asStateFlow()

    private val _resolutionLabel = MutableStateFlow("")
    val resolutionLabel: StateFlow<String> = _resolutionLabel.asStateFlow()

    @Volatile
    var onFrameEncoded: ((ByteArray) -> Unit)? = null

    @Volatile
    var onProjectionStoppedBySystem: (() -> Unit)? = null

    @Volatile
    var onStopRequestedFromNotification: (() -> Unit)? = null

    @Volatile
    var onCaptureError: ((String) -> Unit)? = null

    val forceNextFrame = java.util.concurrent.atomic.AtomicBoolean(false)

    fun requestImmediateFrame() {
        forceNextFrame.set(true)
    }

    internal fun setSharingActive(active: Boolean, resolution: String = "") {
        _isScreenSharing.value = active
        _resolutionLabel.value = if (active) resolution else ""
        if (!active) forceNextFrame.set(false)
    }
}

/**
 * Foreground service compliant with Android 14–16 MediaProjection & Microphone requirements.
 * Starts foreground BEFORE calling `getMediaProjection`, registers `MediaProjection.Callback`,
 * and tears down all display/image/projection resources cleanly when stopped or revoked.
 */
class LiveScreenShareService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val lastFrameSentMs = AtomicLong(0L)
    private var frameIntervalMs: Long = 1000L
    private var jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY
    private var maxEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            teardownCapture()
            LiveScreenShareBridge.setSharingActive(false)
            LiveScreenShareBridge.onProjectionStoppedBySystem?.invoke()
            stopForegroundCompat()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALL -> {
                teardownCapture()
                LiveScreenShareBridge.setSharingActive(false)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_FROM_NOTIF -> {
                teardownCapture()
                LiveScreenShareBridge.setSharingActive(false)
                LiveScreenShareBridge.onStopRequestedFromNotification?.invoke()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_PROJECTION_ONLY -> {
                teardownCapture()
                LiveScreenShareBridge.setSharingActive(false)
                startForegroundSafe(withProjection = false, detail = "Sesi suara Gemini Live aktif")
                return START_NOT_STICKY
            }

            ACTION_START_VOICE_ONLY -> {
                val model = intent.getStringExtra(EXTRA_MODEL_ID) ?: LiveModelCatalog.DEFAULT_LIVE_MODEL_ID
                val ok = startForegroundSafe(withProjection = false, detail = "Terhubung ke $model · suara dua arah aktif")
                if (!ok) {
                    LiveScreenShareBridge.onCaptureError?.invoke("Gagal memulai layanan foreground Gemini Live.")
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_START_SCREEN_SHARE -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val dataIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val fps = intent.getIntExtra(EXTRA_FPS, LiveModelCatalog.DEFAULT_FPS).coerceIn(1, 2)
                frameIntervalMs = 1000L / fps
                jpegQuality = intent.getIntExtra(EXTRA_JPEG_QUALITY, LiveModelCatalog.DEFAULT_JPEG_QUALITY)
                maxEdgePx = intent.getIntExtra(EXTRA_MAX_EDGE_PX, LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX)
                val model = intent.getStringExtra(EXTRA_MODEL_ID) ?: LiveModelCatalog.DEFAULT_LIVE_MODEL_ID

                if (resultCode != Activity.RESULT_OK || dataIntent == null) {
                    LiveScreenShareBridge.onCaptureError?.invoke("Izin berbagi layar dibatalkan.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                // Android 14+ mandates calling startForeground with MEDIA_PROJECTION BEFORE getMediaProjection.
                val fgOk = startForegroundSafe(
                    withProjection = true,
                    detail = "Overlay & layar $model aktif ($fps FPS) · ketuk Hentikan kapan saja",
                )
                if (!fgOk) {
                    LiveScreenShareBridge.onCaptureError?.invoke("Sistem menolak layanan foreground berbagi layar.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startProjection(resultCode, dataIntent)
                return START_NOT_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        teardownCapture()
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.onStopRequestedFromNotification?.invoke()
        stopForegroundCompat()
        stopSelf(startId)
    }

    override fun onDestroy() {
        teardownCapture()
        LiveScreenShareBridge.setSharingActive(false)
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startForegroundSafe(withProjection: Boolean, detail: String): Boolean {
        ensureChannel(this)
        val notification = buildNotification(detail)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val fgsType = if (withProjection) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrDefault(false)
    }

    private fun startProjection(resultCode: Int, dataIntent: Intent) {
        teardownCapture()
        val mgr = getSystemService(MediaProjectionManager::class.java)
        if (mgr == null) {
            LiveScreenShareBridge.onCaptureError?.invoke("MediaProjection tidak tersedia di perangkat ini.")
            stopForegroundCompat()
            stopSelf()
            return
        }

        val projection = runCatching { mgr.getMediaProjection(resultCode, dataIntent) }.getOrNull()
        if (projection == null) {
            LiveScreenShareBridge.onCaptureError?.invoke("Gagal memperoleh sesi tangkapan layar.")
            stopForegroundCompat()
            stopSelf()
            return
        }

        val thread = HandlerThread("adam-live-screen").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler
        mediaProjection = projection
        projection.registerCallback(projectionCallback, handler)

        val (rawW, rawH, densityDpi) = resolveDisplayGeometry()
        val scaled = LiveScreenFrameEncoder.calculateScaledSize(rawW, rawH, maxEdgePx)
        val reader = ImageReader.newInstance(scaled.width, scaled.height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        lastFrameSentMs.set(0L)

        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                val prev = lastFrameSentMs.get()
                val forced = LiveScreenShareBridge.forceNextFrame.compareAndSet(true, false)
                if (!forced && now - prev < frameIntervalMs) return@setOnImageAvailableListener
                if (!forced && !lastFrameSentMs.compareAndSet(prev, now)) return@setOnImageAvailableListener
                if (forced) lastFrameSentMs.set(now)
                val jpeg = LiveScreenFrameEncoder.encodeImageToJpeg(image, jpegQuality)
                if (jpeg != null && jpeg.isNotEmpty()) {
                    LiveScreenShareBridge.onFrameEncoded?.invoke(jpeg)
                }
            } finally {
                runCatching { image.close() }
            }
        }, handler)

        val display = runCatching {
            projection.createVirtualDisplay(
                "AdamStudioLiveScreen",
                scaled.width,
                scaled.height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }.getOrNull()

        if (display == null) {
            teardownCapture()
            LiveScreenShareBridge.onCaptureError?.invoke("Gagal membuat virtual display untuk berbagi layar.")
            stopForegroundCompat()
            stopSelf()
            return
        }

        virtualDisplay = display
        LiveScreenShareBridge.setSharingActive(true, "${scaled.width}×${scaled.height}")
    }

    private fun resolveDisplayGeometry(): Triple<Int, Int, Int> {
        val real = LiveDisplayGeometry.resolveRealDisplayMetrics(this)
        return Triple(real.widthPx.coerceAtLeast(360), real.heightPx.coerceAtLeast(640), real.densityDpi)
    }

    private fun teardownCapture() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }

    private fun stopForegroundCompat() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun buildNotification(detail: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            2001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, LiveScreenShareService::class.java).apply {
            action = ACTION_STOP_FROM_NOTIF
        }
        val stopPending = PendingIntent.getService(
            this,
            2002,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.live_screen_share_title))
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(0, "Hentikan", stopPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "adam_live_screen_share_channel"
        const val NOTIFICATION_ID = 4208

        private const val ACTION_START_VOICE_ONLY = "com.adamstudio.workspace.live.START_VOICE"
        private const val ACTION_START_SCREEN_SHARE = "com.adamstudio.workspace.live.START_SCREEN_SHARE"
        private const val ACTION_STOP_PROJECTION_ONLY = "com.adamstudio.workspace.live.STOP_PROJECTION"
        private const val ACTION_STOP_ALL = "com.adamstudio.workspace.live.STOP_ALL"
        private const val ACTION_STOP_FROM_NOTIF = "com.adamstudio.workspace.live.STOP_FROM_NOTIF"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val EXTRA_MODEL_ID = "extra_model_id"
        private const val EXTRA_FPS = "extra_fps"
        private const val EXTRA_JPEG_QUALITY = "extra_jpeg_quality"
        private const val EXTRA_MAX_EDGE_PX = "extra_max_edge_px"

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.live_screen_share_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.live_screen_share_channel_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }

        fun startVoiceOnly(context: Context, modelId: String) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LiveScreenShareService::class.java).apply {
                action = ACTION_START_VOICE_ONLY
                putExtra(EXTRA_MODEL_ID, modelId)
            }
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
        }

        fun startScreenShare(
            context: Context,
            resultCode: Int,
            data: Intent,
            modelId: String,
            fps: Int = LiveModelCatalog.DEFAULT_FPS,
            jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
            maxEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
        ) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LiveScreenShareService::class.java).apply {
                action = ACTION_START_SCREEN_SHARE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_MODEL_ID, modelId)
                putExtra(EXTRA_FPS, fps)
                putExtra(EXTRA_JPEG_QUALITY, jpegQuality)
                putExtra(EXTRA_MAX_EDGE_PX, maxEdgePx)
            }
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
        }

        fun stopProjectionKeepVoice(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LiveScreenShareService::class.java).apply {
                action = ACTION_STOP_PROJECTION_ONLY
            }
            runCatching { appCtx.startService(intent) }
        }

        fun stopAll(context: Context) {
            LiveScreenShareBridge.setSharingActive(false)
            val appCtx = context.applicationContext
            runCatching { appCtx.stopService(Intent(appCtx, LiveScreenShareService::class.java)) }
        }
    }
}
