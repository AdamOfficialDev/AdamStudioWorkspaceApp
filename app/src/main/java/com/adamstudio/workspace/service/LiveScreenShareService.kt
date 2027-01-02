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
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.MainActivity
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.harness.live.LivePipelineTelemetry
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

    private val _isPrivacyPaused = MutableStateFlow(false)
    val isPrivacyPaused: StateFlow<Boolean> = _isPrivacyPaused.asStateFlow()

    private val _isLowBandwidthMode = MutableStateFlow(false)
    val isLowBandwidthMode: StateFlow<Boolean> = _isLowBandwidthMode.asStateFlow()

    @Volatile
    var onFrameEncoded: ((ByteArray) -> Boolean)? = null

    @Volatile
    var onFrameArgb: ((IntArray, Int, Int) -> Boolean)? = null

    @Volatile
    var onProjectionStoppedBySystem: (() -> Unit)? = null

    @Volatile
    var onStopRequestedFromNotification: (() -> Unit)? = null

    @Volatile
    var onCaptureError: ((String) -> Unit)? = null

    val forceNextFrame = java.util.concurrent.atomic.AtomicBoolean(false)

    val telemetry: LivePipelineTelemetry = LivePipelineTelemetry()

    @Volatile
    internal var onImmediateFrameRequested: (() -> Unit)? = null

    fun requestImmediateFrame() {
        if (_isPrivacyPaused.value) return
        forceNextFrame.set(true)
        onImmediateFrameRequested?.invoke()
    }

    fun setPrivacyPaused(paused: Boolean) {
        _isPrivacyPaused.value = paused
        if (!paused && _isScreenSharing.value) {
            forceNextFrame.set(true)
            onImmediateFrameRequested?.invoke()
        }
    }

    fun setLowBandwidthMode(enabled: Boolean) {
        _isLowBandwidthMode.value = enabled
    }

    data class ActiveCaptureGeometry(
        val displayWidthPx: Int = 0,
        val displayHeightPx: Int = 0,
        val frameWidthPx: Int = 0,
        val frameHeightPx: Int = 0,
        val rotationDegrees: Int = 0,
        val orientation: String = "",
    )

    @Volatile
    private var activeGeometry: ActiveCaptureGeometry = ActiveCaptureGeometry()

    fun getActiveCaptureGeometry(): ActiveCaptureGeometry = activeGeometry

    internal fun updateCaptureGeometry(
        displayWidthPx: Int,
        displayHeightPx: Int,
        frameWidthPx: Int,
        frameHeightPx: Int,
        rotationDegrees: Int,
        orientation: String,
    ) {
        activeGeometry = ActiveCaptureGeometry(
            displayWidthPx = displayWidthPx.coerceAtLeast(0),
            displayHeightPx = displayHeightPx.coerceAtLeast(0),
            frameWidthPx = frameWidthPx.coerceAtLeast(0),
            frameHeightPx = frameHeightPx.coerceAtLeast(0),
            rotationDegrees = rotationDegrees,
            orientation = orientation,
        )
    }

    @Volatile
    internal var latestFrameJpegProvider: (() -> ByteArray?)? = null

    @Volatile
    internal var sharpFrameJpegProvider: ((maxEdgePx: Int, jpegQuality: Int) -> ByteArray?)? = null

    private val currentFrameChangeTokenRef = java.util.concurrent.atomic.AtomicLong(0L)

    /** Lightweight monotonically changing frame token (zero pixel copy, zero JPEG encode). */
    fun currentFrameChangeToken(): Long = currentFrameChangeTokenRef.get()

    internal fun updateFrameChangeToken(signature: Long) {
        currentFrameChangeTokenRef.set(signature)
    }

    /**
     * Returns the freshest frame directly from the active real-time MediaProjection stream
     * (WebSocket JPEG cache or WebRTC ARGB buffer), returning null when sharing is off or paused
     * for privacy on sensitive apps.
     */
    fun captureLatestFrameJpeg(): ByteArray? {
        if (!_isScreenSharing.value || _isPrivacyPaused.value) return null
        return runCatching { latestFrameJpegProvider?.invoke() }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns a sharper on-demand JPEG snapshot from the live frame buffer (decoupled from
     * low-FPS WebRTC bitrate caps) for visual disambiguation & Set-of-Mark annotation.
     */
    fun captureSharpFrameJpeg(maxEdgePx: Int = 1024, jpegQuality: Int = 84): ByteArray? {
        if (!_isScreenSharing.value || _isPrivacyPaused.value) return null
        return runCatching {
            sharpFrameJpegProvider?.invoke(maxEdgePx, jpegQuality)
                ?: latestFrameJpegProvider?.invoke()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Requests an immediate frame capture and waits up to [timeoutMs] for [telemetry.currentFrameSeq]
     * to advance past [afterSeq], returning the newest sharp JPEG (or latest available fallback on timeout).
     */
    suspend fun awaitFreshFrameJpeg(
        afterSeq: Long,
        timeoutMs: Long = 240L,
        maxEdgePx: Int = 1024,
        jpegQuality: Int = 84,
        requireFreshAfterSeq: Boolean = false,
    ): ByteArray? {
        if (!_isScreenSharing.value || _isPrivacyPaused.value) return null
        requestImmediateFrame()
        val deadlineMs = (System.nanoTime() / 1_000_000L) + timeoutMs.coerceIn(0L, 1_500L)
        while (afterSeq >= 0L &&
            telemetry.currentFrameSeq() <= afterSeq &&
            (System.nanoTime() / 1_000_000L) < deadlineMs
        ) {
            kotlinx.coroutines.delay(12L)
        }
        if (requireFreshAfterSeq && afterSeq >= 0L && telemetry.currentFrameSeq() <= afterSeq) {
            return null
        }
        return captureSharpFrameJpeg(maxEdgePx = maxEdgePx, jpegQuality = jpegQuality)
    }

    internal fun setSharingActive(active: Boolean, resolution: String = "") {
        _isScreenSharing.value = active
        _resolutionLabel.value = if (active) resolution else ""
        if (!active) {
            forceNextFrame.set(false)
            _isPrivacyPaused.value = false
            _isLowBandwidthMode.value = false
            latestFrameJpegProvider = null
            sharpFrameJpegProvider = null
            currentFrameChangeTokenRef.set(0L)
            activeGeometry = ActiveCaptureGeometry()
        }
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
    @Volatile
    private var imageReader: ImageReader? = null
    private val imageReaderLock = Any()
    private val captureGeneration = AtomicLong(0L)
    private var displayManager: DisplayManager? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val frameScratch = LiveScreenFrameEncoder.FrameScratch()
    private val lastFrameSentMs = AtomicLong(0L)
    private val lastFrameSignature = AtomicLong(0L)
    private val hasFrameSignature = java.util.concurrent.atomic.AtomicBoolean(false)
    private val consecutiveStaticFrames = java.util.concurrent.atomic.AtomicInteger(0)
    private data class CachedJpegSnapshot(
        val frameSignature: Long,
        val frameRefId: Int,
        val frameSeq: Long,
        val maxEdgePx: Int,
        val jpegQuality: Int,
        val width: Int,
        val height: Int,
        val bytes: ByteArray,
    )

    @Volatile
    private var lastEncodedJpeg: ByteArray? = null
    @Volatile
    private var lastArgbFrame: LiveScreenFrameEncoder.ArgbFrame? = null
    @Volatile
    private var lastCachedLatestJpeg: CachedJpegSnapshot? = null
    @Volatile
    private var lastCachedSharpJpeg: CachedJpegSnapshot? = null
    @Volatile
    private var activeRawWidth: Int = 0
    @Volatile
    private var activeRawHeight: Int = 0
    @Volatile
    private var activeScaledWidth: Int = 0
    @Volatile
    private var activeScaledHeight: Int = 0
    private var minFrameIntervalMs: Long = LiveModelCatalog.DEFAULT_MIN_CHANGE_INTERVAL_MS
    private var keepaliveIntervalMs: Long = LiveModelCatalog.DEFAULT_KEEPALIVE_INTERVAL_MS
    private var jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY
    private var maxEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX

    private val captureHeartbeatRunnable = object : Runnable {
        override fun run() {
            val handler = captureHandler ?: return
            if (virtualDisplay == null) return
            try {
                runCatching { pushCachedFrameIfDue(fromHeartbeat = true) }
            } finally {
                if (captureHandler === handler && virtualDisplay != null) {
                    val adaptive = LiveScreenFrameEncoder.computeAdaptiveIntervals(
                        baseMinIntervalMs = minFrameIntervalMs,
                        baseKeepaliveMs = keepaliveIntervalMs,
                        consecutiveStaticFrames = consecutiveStaticFrames.get(),
                        isLowBandwidth = LiveScreenShareBridge.isLowBandwidthMode.value,
                    )
                    handler.postDelayed(this, adaptive.keepaliveMs.coerceIn(150L, 2_500L))
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY || displayId == Display.INVALID_DISPLAY) {
                captureHandler?.post { maybeReconfigureDisplayForRotation() }
            }
        }
    }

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
                val fps = intent.getIntExtra(EXTRA_FPS, LiveModelCatalog.DEFAULT_FPS).coerceIn(1, LiveModelCatalog.MAX_FPS)
                minFrameIntervalMs = (1000L / fps).coerceIn(33L, 1000L)
                keepaliveIntervalMs = LiveModelCatalog.DEFAULT_KEEPALIVE_INTERVAL_MS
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        captureHandler?.post { maybeReconfigureDisplayForRotation() }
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

        val realMetrics = LiveDisplayGeometry.resolveRealDisplayMetrics(this)
        val rawW = realMetrics.widthPx.coerceAtLeast(320)
        val rawH = realMetrics.heightPx.coerceAtLeast(320)
        val densityDpi = realMetrics.densityDpi
        val scaled = LiveScreenFrameEncoder.calculateScaledSize(rawW, rawH, maxEdgePx)
        val expectedGen = captureGeneration.incrementAndGet()
        val reader = createConfiguredImageReader(scaled.width, scaled.height, handler, expectedGen)
        synchronized(imageReaderLock) {
            imageReader = reader
        }
        activeRawWidth = rawW
        activeRawHeight = rawH
        activeScaledWidth = scaled.width
        activeScaledHeight = scaled.height
        LiveScreenShareBridge.updateCaptureGeometry(
            displayWidthPx = rawW,
            displayHeightPx = rawH,
            frameWidthPx = scaled.width,
            frameHeightPx = scaled.height,
            rotationDegrees = realMetrics.rotationDegrees,
            orientation = realMetrics.orientation,
        )
        lastFrameSentMs.set(0L)
        lastFrameSignature.set(0L)
        hasFrameSignature.set(false)
        lastEncodedJpeg = null
        lastArgbFrame = null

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
        val dm = getSystemService(DisplayManager::class.java)
        displayManager = dm
        runCatching { dm?.registerDisplayListener(displayListener, handler) }
        LiveScreenShareBridge.onImmediateFrameRequested = {
            captureHandler?.post { pushCachedFrameIfDue(fromHeartbeat = false) }
        }
        handler.removeCallbacks(captureHeartbeatRunnable)
        handler.postDelayed(captureHeartbeatRunnable, keepaliveIntervalMs.coerceIn(150L, 900L))
        LiveScreenShareBridge.setSharingActive(true, "${scaled.width}×${scaled.height}")
    }

    private data class PendingFrameDispatch(
        val argbCallback: ((IntArray, Int, Int) -> Boolean)?,
        val argbFrame: LiveScreenFrameEncoder.ArgbFrame?,
        val jpegBytes: ByteArray?,
        val signature: Long,
        val sigChanged: Boolean,
        val forced: Boolean,
        val captureStartMs: Long,
        val encodeMs: Long,
        val nowMs: Long,
    )

    private fun createConfiguredImageReader(
        width: Int,
        height: Int,
        handler: Handler,
        expectedGen: Long,
    ): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            handleImageAvailable(r, expectedGen)
        }, handler)
        return reader
    }

    /**
     * Handles an [ImageReader] frame callback under [imageReaderLock] so concurrent teardown or
     * rotation cannot close the [ImageReader] or recycle [frameScratch] while the buffer is read.
     * Frame callbacks are dispatched strictly outside the lock to prevent deadlocks.
     */
    internal fun handleImageAvailable(reader: ImageReader, expectedGen: Long) {
        val pendingDispatch = synchronized(imageReaderLock) {
            if (imageReader !== reader || captureGeneration.get() != expectedGen) {
                return
            }
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
            try {
                if (LiveScreenShareBridge.isPrivacyPaused.value) {
                    return
                }
                processAcquiredImageLocked(image)
            } catch (_: IllegalStateException) {
                // Image or ImageReader was invalidated/closed concurrently before or during read.
                null
            } finally {
                runCatching { image.close() }
            }
        } ?: return

        if (captureGeneration.get() != expectedGen) return
        dispatchCapturedFrame(pendingDispatch, expectedGen)
    }

    private fun processAcquiredImageLocked(image: Image): PendingFrameDispatch? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val captureStartMs = android.os.SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val prevMs = lastFrameSentMs.get()
        val forced = LiveScreenShareBridge.forceNextFrame.get()
        val adaptive = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = minFrameIntervalMs,
            baseKeepaliveMs = keepaliveIntervalMs,
            consecutiveStaticFrames = consecutiveStaticFrames.get(),
            isLowBandwidth = LiveScreenShareBridge.isLowBandwidthMode.value,
        )

        // Fast pre-gate: avoid scanning pixel buffers when minIntervalMs has not elapsed yet.
        if (!LiveScreenFrameEncoder.shouldCheckSignature(
                nowMs = now,
                lastSentMs = prevMs,
                minIntervalMs = adaptive.minIntervalMs,
                keepaliveMs = adaptive.keepaliveMs,
                forced = forced,
            )
        ) {
            return null
        }

        val signature = LiveScreenFrameEncoder.computeFrameSignature(
            buffer = buffer,
            width = image.width,
            height = image.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
        )
        val hadSig = hasFrameSignature.get()
        val sigChanged = !hadSig || signature != lastFrameSignature.get()

        if (!LiveScreenFrameEncoder.shouldSendFrame(
                nowMs = now,
                lastSentMs = prevMs,
                minIntervalMs = adaptive.minIntervalMs,
                keepaliveMs = adaptive.keepaliveMs,
                forced = forced,
                signatureChanged = sigChanged,
            )
        ) {
            return null
        }

        val argbCallback = LiveScreenShareBridge.onFrameArgb
        if (argbCallback != null) {
            val encodeStartMs = android.os.SystemClock.elapsedRealtime()
            val frame = LiveScreenFrameEncoder.extractArgbPixels(image, frameScratch)
            val encodeMs = (android.os.SystemClock.elapsedRealtime() - encodeStartMs).coerceAtLeast(0L)
            if (frame == null) return null
            val cached = frameScratch.swapCaptureToCache(frame.width, frame.height) ?: frame
            lastArgbFrame = cached
            lastCachedLatestJpeg = null
            lastCachedSharpJpeg = null
            LiveScreenShareBridge.updateFrameChangeToken(signature)
            LiveScreenShareBridge.latestFrameJpegProvider = ::snapshotLatestFrameJpeg
            LiveScreenShareBridge.sharpFrameJpegProvider = ::snapshotSharpFrameJpeg
            return PendingFrameDispatch(
                argbCallback = argbCallback,
                argbFrame = cached,
                jpegBytes = null,
                signature = signature,
                sigChanged = sigChanged,
                forced = forced,
                captureStartMs = captureStartMs,
                encodeMs = encodeMs,
                nowMs = now,
            )
        }

        val encodeStartMs = android.os.SystemClock.elapsedRealtime()
        val jpeg = LiveScreenFrameEncoder.encodeImageToJpeg(image, jpegQuality, frameScratch)
        val encodeMs = (android.os.SystemClock.elapsedRealtime() - encodeStartMs).coerceAtLeast(0L)
        if (jpeg == null || jpeg.isEmpty()) return null
        lastEncodedJpeg = jpeg
        LiveScreenShareBridge.updateFrameChangeToken(signature)
        LiveScreenShareBridge.latestFrameJpegProvider = ::snapshotLatestFrameJpeg
        LiveScreenShareBridge.sharpFrameJpegProvider = ::snapshotSharpFrameJpeg
        return PendingFrameDispatch(
            argbCallback = null,
            argbFrame = null,
            jpegBytes = jpeg,
            signature = signature,
            sigChanged = sigChanged,
            forced = forced,
            captureStartMs = captureStartMs,
            encodeMs = encodeMs,
            nowMs = now,
        )
    }

    private fun dispatchCapturedFrame(pending: PendingFrameDispatch, expectedGen: Long) {
        val enqueued = if (pending.argbFrame != null && pending.argbCallback != null) {
            runCatching {
                pending.argbCallback.invoke(
                    pending.argbFrame.pixels,
                    pending.argbFrame.width,
                    pending.argbFrame.height,
                )
            }.getOrDefault(false)
        } else if (pending.jpegBytes != null) {
            runCatching {
                LiveScreenShareBridge.onFrameEncoded?.invoke(pending.jpegBytes) == true
            }.getOrDefault(false)
        } else {
            return
        }

        if (captureGeneration.get() != expectedGen) return
        val captureMs = (android.os.SystemClock.elapsedRealtime() - pending.captureStartMs).coerceAtLeast(0L)
        LiveScreenShareBridge.telemetry.recordFrameCapture(
            captureMs = captureMs,
            encodeMs = pending.encodeMs,
            sent = shouldCommitFrameState(enqueued),
            nowMs = pending.nowMs,
        )
        if (shouldCommitFrameState(enqueued)) {
            if (pending.forced) {
                LiveScreenShareBridge.forceNextFrame.set(false)
            }
            if (pending.sigChanged || pending.forced) {
                consecutiveStaticFrames.set(0)
            } else {
                consecutiveStaticFrames.incrementAndGet()
            }
            lastFrameSignature.set(pending.signature)
            hasFrameSignature.set(true)
            lastFrameSentMs.set(pending.nowMs)
        } else {
            // Backpressure dropped this frame: keep forceNextFrame armed so the fresh screen
            // retries immediately once the egress queue drains instead of waiting.
            LiveScreenShareBridge.forceNextFrame.set(true)
        }
    }

    /**
     * Keeps the real-time screen stream uninterrupted even when SurfaceFlinger is momentarily idle,
     * and responds immediately to [LiveScreenShareBridge.requestImmediateFrame] across both
     * WebRTC ARGB VideoTrack and WebSocket JPEG transports.
     */
    private fun pushCachedFrameIfDue(fromHeartbeat: Boolean) {
        if (LiveScreenShareBridge.isPrivacyPaused.value) return
        val now = System.currentTimeMillis()
        val elapsed = (now - lastFrameSentMs.get()).coerceAtLeast(0L)
        val forced = LiveScreenShareBridge.forceNextFrame.get()
        val adaptive = LiveScreenFrameEncoder.computeAdaptiveIntervals(
            baseMinIntervalMs = minFrameIntervalMs,
            baseKeepaliveMs = keepaliveIntervalMs,
            consecutiveStaticFrames = consecutiveStaticFrames.get(),
            isLowBandwidth = LiveScreenShareBridge.isLowBandwidthMode.value,
        )
        val due = (forced && elapsed >= adaptive.minIntervalMs.coerceAtMost(CACHED_REPUSH_MIN_MS)) ||
            (fromHeartbeat && elapsed >= adaptive.keepaliveMs)
        if (!due) return

        val argbCallback = LiveScreenShareBridge.onFrameArgb
        if (argbCallback != null) {
            val cachedArgb = lastArgbFrame ?: return
            val sent = runCatching {
                argbCallback(cachedArgb.pixels, cachedArgb.width, cachedArgb.height)
            }.getOrDefault(false)
            if (sent) {
                lastFrameSentMs.set(now)
                if (fromHeartbeat && !forced) consecutiveStaticFrames.incrementAndGet()
            }
            return
        }

        val cached = lastEncodedJpeg ?: return
        val sent = runCatching { LiveScreenShareBridge.onFrameEncoded?.invoke(cached) == true }.getOrDefault(false)
        if (sent) {
            lastFrameSentMs.set(now)
            if (fromHeartbeat && !forced) consecutiveStaticFrames.incrementAndGet()
        }
    }

    /**
     * Category A.3 fix: recreate ImageReader and resize VirtualDisplay when orientation/resolution changes
     * so captured frames stay aligned with real device coordinates (portrait <-> landscape).
     */
    private fun maybeReconfigureDisplayForRotation() {
        val display = virtualDisplay ?: return
        val handler = captureHandler ?: return
        val realMetrics = LiveDisplayGeometry.resolveRealDisplayMetrics(this)
        val rawW = realMetrics.widthPx.coerceAtLeast(320)
        val rawH = realMetrics.heightPx.coerceAtLeast(320)
        val densityDpi = realMetrics.densityDpi
        if (rawW == activeRawWidth && rawH == activeRawHeight) {
            LiveScreenShareBridge.updateCaptureGeometry(
                displayWidthPx = rawW,
                displayHeightPx = rawH,
                frameWidthPx = activeScaledWidth,
                frameHeightPx = activeScaledHeight,
                rotationDegrees = realMetrics.rotationDegrees,
                orientation = realMetrics.orientation,
            )
            return
        }
        val scaled = LiveScreenFrameEncoder.calculateScaledSize(rawW, rawH, maxEdgePx)
        if (scaled.width == activeScaledWidth && scaled.height == activeScaledHeight) {
            activeRawWidth = rawW
            activeRawHeight = rawH
            LiveScreenShareBridge.updateCaptureGeometry(
                displayWidthPx = rawW,
                displayHeightPx = rawH,
                frameWidthPx = scaled.width,
                frameHeightPx = scaled.height,
                rotationDegrees = realMetrics.rotationDegrees,
                orientation = realMetrics.orientation,
            )
            return
        }

        val oldReader = synchronized(imageReaderLock) { imageReader }
        val expectedGen = captureGeneration.get()
        val newReader = createConfiguredImageReader(scaled.width, scaled.height, handler, expectedGen)
        val ok = runCatching {
            display.setSurface(newReader.surface)
            display.resize(scaled.width, scaled.height, densityDpi)
            true
        }.getOrDefault(false)

        if (!ok) {
            runCatching {
                newReader.setOnImageAvailableListener(null, null)
                newReader.close()
            }
            return
        }

        val installed = synchronized(imageReaderLock) {
            if (captureGeneration.get() != expectedGen || virtualDisplay !== display) {
                false
            } else {
                imageReader = newReader
                runCatching {
                    oldReader?.setOnImageAvailableListener(null, null)
                    oldReader?.close()
                }
                true
            }
        }
        if (!installed) {
            runCatching {
                newReader.setOnImageAvailableListener(null, null)
                newReader.close()
            }
            return
        }
        activeRawWidth = rawW
        activeRawHeight = rawH
        activeScaledWidth = scaled.width
        activeScaledHeight = scaled.height
        LiveScreenShareBridge.updateCaptureGeometry(
            displayWidthPx = rawW,
            displayHeightPx = rawH,
            frameWidthPx = scaled.width,
            frameHeightPx = scaled.height,
            rotationDegrees = realMetrics.rotationDegrees,
            orientation = realMetrics.orientation,
        )
        hasFrameSignature.set(false)
        consecutiveStaticFrames.set(0)
        lastEncodedJpeg = null
        lastArgbFrame = null
        lastCachedLatestJpeg = null
        lastCachedSharpJpeg = null
        LiveScreenShareBridge.updateFrameChangeToken(0L)
        LiveScreenShareBridge.forceNextFrame.set(true)
        LiveScreenShareBridge.setSharingActive(true, "${scaled.width}×${scaled.height}")
    }

    private fun resolveDisplayGeometry(): Triple<Int, Int, Int> {
        val real = LiveDisplayGeometry.resolveRealDisplayMetrics(this)
        return Triple(real.widthPx.coerceAtLeast(320), real.heightPx.coerceAtLeast(320), real.densityDpi)
    }

    internal fun teardownCapture() {
        LiveScreenShareBridge.onImmediateFrameRequested = null
        captureGeneration.incrementAndGet()
        captureHandler?.removeCallbacks(captureHeartbeatRunnable)
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        displayManager = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        synchronized(imageReaderLock) {
            val readerToClose = imageReader
            imageReader = null
            runCatching {
                readerToClose?.setOnImageAvailableListener(null, null)
                readerToClose?.close()
            }
            frameScratch.release()
            lastEncodedJpeg = null
            lastArgbFrame = null
            lastCachedLatestJpeg = null
            lastCachedSharpJpeg = null
        }
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
        LiveScreenShareBridge.latestFrameJpegProvider = null
        LiveScreenShareBridge.sharpFrameJpegProvider = null
        LiveScreenShareBridge.updateFrameChangeToken(0L)
        activeRawWidth = 0
        activeRawHeight = 0
        activeScaledWidth = 0
        activeScaledHeight = 0
        hasFrameSignature.set(false)
        lastFrameSignature.set(0L)
        consecutiveStaticFrames.set(0)
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }

    private fun readSafeArgbSnapshot(): LiveScreenFrameEncoder.ArgbFrame? {
        frameScratch.copyCachedArgbFrame()?.let { return it }
        val fallback = lastArgbFrame ?: return null
        val needed = fallback.width * fallback.height
        if (fallback.width <= 0 || fallback.height <= 0 || needed <= 0 || fallback.pixels.size < needed) {
            return null
        }
        return LiveScreenFrameEncoder.ArgbFrame(
            pixels = fallback.pixels.copyOf(needed),
            width = fallback.width,
            height = fallback.height,
        )
    }

    private fun snapshotLatestFrameJpeg(): ByteArray? {
        if (LiveScreenShareBridge.isPrivacyPaused.value) return null
        val cachedJpeg = lastEncodedJpeg
        if (cachedJpeg != null && cachedJpeg.isNotEmpty()) return cachedJpeg
        val rawArgbRef = lastArgbFrame
        val curSig = lastFrameSignature.get()
        val curSeq = LiveScreenShareBridge.telemetry.currentFrameSeq()
        val refId = System.identityHashCode(rawArgbRef)
        val cachedLatest = lastCachedLatestJpeg
        val targetQuality = jpegQuality.coerceIn(60, 75)
        if (cachedLatest != null &&
            cachedLatest.frameSignature == curSig &&
            cachedLatest.frameSeq == curSeq &&
            cachedLatest.frameRefId == refId &&
            cachedLatest.jpegQuality == targetQuality &&
            cachedLatest.bytes.isNotEmpty()
        ) {
            return cachedLatest.bytes
        }
        val cachedArgb = readSafeArgbSnapshot() ?: return null
        val streamMaxEdge = maxOf(cachedArgb.width, cachedArgb.height)
        val encoded = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
            frame = cachedArgb,
            jpegQuality = targetQuality,
            maxEdgePx = streamMaxEdge,
        ) ?: return null
        if (encoded.isNotEmpty()) {
            lastCachedLatestJpeg = CachedJpegSnapshot(
                frameSignature = curSig,
                frameRefId = refId,
                frameSeq = curSeq,
                maxEdgePx = streamMaxEdge,
                jpegQuality = targetQuality,
                width = cachedArgb.width,
                height = cachedArgb.height,
                bytes = encoded,
            )
        }
        return encoded
    }

    private fun snapshotSharpFrameJpeg(maxEdgePx: Int, jpegQuality: Int): ByteArray? {
        if (LiveScreenShareBridge.isPrivacyPaused.value) return null
        val targetQuality = jpegQuality.coerceIn(60, 92)
        val rawArgbRef = lastArgbFrame
        val curSig = lastFrameSignature.get()
        val curSeq = LiveScreenShareBridge.telemetry.currentFrameSeq()
        val refId = System.identityHashCode(rawArgbRef)
        val cachedSharp = lastCachedSharpJpeg
        if (cachedSharp != null &&
            cachedSharp.frameSignature == curSig &&
            cachedSharp.frameSeq == curSeq &&
            cachedSharp.frameRefId == refId &&
            cachedSharp.maxEdgePx == maxEdgePx &&
            cachedSharp.jpegQuality == targetQuality &&
            cachedSharp.bytes.isNotEmpty()
        ) {
            return cachedSharp.bytes
        }
        val cachedArgb = readSafeArgbSnapshot()
        if (cachedArgb != null) {
            val maxEdge = maxEdgePx.coerceIn(480, 1440).coerceAtMost(maxOf(cachedArgb.width, cachedArgb.height))
            val sharp = LiveScreenFrameEncoder.encodeArgbFrameToJpeg(
                frame = cachedArgb,
                jpegQuality = targetQuality,
                maxEdgePx = maxEdge,
            )
            if (sharp != null && sharp.isNotEmpty()) {
                lastCachedSharpJpeg = CachedJpegSnapshot(
                    frameSignature = curSig,
                    frameRefId = refId,
                    frameSeq = curSeq,
                    maxEdgePx = maxEdgePx,
                    jpegQuality = targetQuality,
                    width = cachedArgb.width,
                    height = cachedArgb.height,
                    bytes = sharp,
                )
                return sharp
            }
        }
        val cachedJpeg = lastEncodedJpeg
        if (cachedJpeg != null && cachedJpeg.isNotEmpty()) return cachedJpeg
        return null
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
        private const val CACHED_REPUSH_MIN_MS = 50L

        internal fun shouldCommitFrameState(enqueued: Boolean): Boolean = enqueued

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
