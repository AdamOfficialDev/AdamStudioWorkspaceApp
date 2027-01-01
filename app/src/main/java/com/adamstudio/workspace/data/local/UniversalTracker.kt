package com.adamstudio.workspace.data.local

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.data.model.TrackerEnvironmentHeader
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLastCrash
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerReport
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.data.model.TrackerSummary
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, non-blocking, secret-redacted local flight recorder for Adam Studio.
 */
class UniversalTracker(
    private val storageDir: File? = null,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxMemoryEvents: Int = DEFAULT_MAX_MEMORY_EVENTS,
    private val errorNotifyThrottleMs: Long = DEFAULT_ERROR_NOTIFY_THROTTLE_MS,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val lock = Any()
    private val buffer = ArrayDeque<TrackerEvent>(maxMemoryEvents.coerceAtLeast(16))
    private val unreadIssues = AtomicInteger(0)
    private val lastNotifyByKey = ConcurrentHashMap<String, Long>()
    private val seq = AtomicLong(0L)
    private val crashHandlerInstalled = AtomicBoolean(false)
    private val processSessionId: String = UUID.randomUUID().toString().take(8)

    private var lastCrash: TrackerLastCrash? = null

    private val _snapshot = MutableStateFlow(TrackerSnapshot())
    val snapshot: StateFlow<TrackerSnapshot> = _snapshot.asStateFlow()

    @Volatile
    var onErrorNotified: ((TrackerEvent) -> Unit)? = null

    private data class QueuedWrite(
        val generation: Long,
        val event: TrackerEvent,
    )

    private val clearGeneration = AtomicLong(0L)
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeChannel = Channel<QueuedWrite>(
        capacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val currentFile: File? get() = storageDir?.let { File(it, EVENTS_FILE_NAME) }
    private val backupFile: File? get() = storageDir?.let { File(it, EVENTS_BACKUP_FILE_NAME) }
    private val crashFile: File? get() = storageDir?.let { File(it, CRASH_FILE_NAME) }

    init {
        if (storageDir != null) {
            runCatching {
                storageDir?.mkdirs()
                loadFromDiskLocked()
            }
            startWriterLoop()
        }
        publishSnapshot()
    }

    private fun startWriterLoop() {
        writeScope.launch {
            for (queued in writeChannel) {
                runCatching { appendEventToDisk(queued.event, queued.generation) }
            }
        }
    }

    fun record(
        level: TrackerLevel,
        feature: TrackerFeature,
        event: String,
        message: String,
        sessionId: String = processSessionId,
        durationMs: Long? = null,
        httpStatus: Int? = null,
        details: Map<String, String> = emptyMap(),
        throwable: Throwable? = null,
        rawPreview: String? = null,
        notifyIfError: Boolean = true,
    ): TrackerEvent {
        return try {
            val now = timeProvider()
            val id = "${now}-${seq.incrementAndGet()}"
            val sanitized = TrackerEvent(
                id = id,
                timestampMs = now,
                sessionId = sessionId.ifBlank { processSessionId }.take(32),
                level = level,
                feature = feature,
                event = event.take(80),
                message = UniversalTrackerRedactor.redactText(message, maxChars = 600),
                durationMs = durationMs,
                httpStatus = httpStatus,
                details = UniversalTrackerRedactor.redactDetails(details),
                stackTrace = throwable?.let { UniversalTrackerRedactor.redactThrowable(it) },
                rawPreview = rawPreview?.takeIf { it.isNotBlank() }?.let {
                    UniversalTrackerRedactor.redactText(it, maxChars = 600)
                },
            )
            val writeGen = synchronized(lock) {
                buffer.addLast(sanitized)
                while (buffer.size > maxMemoryEvents) {
                    buffer.removeFirst()
                }
                clearGeneration.get()
            }
            if (isIssueEvent(sanitized)) {
                unreadIssues.incrementAndGet()
            }
            if (storageDir != null) {
                writeChannel.trySend(QueuedWrite(writeGen, sanitized))
            }
            publishSnapshot()
            if (notifyIfError && (level == TrackerLevel.ERROR || level == TrackerLevel.FATAL)) {
                maybeNotifyError(sanitized)
            }
            sanitized
        } catch (_: Throwable) {
            TrackerEvent(
                timestampMs = timeProvider(),
                level = level,
                feature = feature,
                event = event,
                message = message,
            )
        }
    }

    fun info(
        feature: TrackerFeature,
        event: String,
        message: String,
        details: Map<String, String> = emptyMap(),
        durationMs: Long? = null,
        httpStatus: Int? = null,
        sessionId: String = processSessionId,
    ) = record(
        level = TrackerLevel.INFO,
        feature = feature,
        event = event,
        message = message,
        sessionId = sessionId,
        durationMs = durationMs,
        httpStatus = httpStatus,
        details = details,
        notifyIfError = false,
    )

    fun warn(
        feature: TrackerFeature,
        event: String,
        message: String,
        details: Map<String, String> = emptyMap(),
        durationMs: Long? = null,
        httpStatus: Int? = null,
        rawPreview: String? = null,
        sessionId: String = processSessionId,
    ) = record(
        level = TrackerLevel.WARN,
        feature = feature,
        event = event,
        message = message,
        sessionId = sessionId,
        durationMs = durationMs,
        httpStatus = httpStatus,
        details = details,
        rawPreview = rawPreview,
        notifyIfError = false,
    )

    fun error(
        feature: TrackerFeature,
        event: String,
        message: String,
        details: Map<String, String> = emptyMap(),
        durationMs: Long? = null,
        httpStatus: Int? = null,
        throwable: Throwable? = null,
        rawPreview: String? = null,
        sessionId: String = processSessionId,
        notifyIfError: Boolean = true,
    ) = record(
        level = TrackerLevel.ERROR,
        feature = feature,
        event = event,
        message = message,
        sessionId = sessionId,
        durationMs = durationMs,
        httpStatus = httpStatus,
        details = details,
        throwable = throwable,
        rawPreview = rawPreview,
        notifyIfError = notifyIfError,
    )

    fun fatal(
        feature: TrackerFeature,
        event: String,
        message: String,
        throwable: Throwable? = null,
        details: Map<String, String> = emptyMap(),
        sessionId: String = processSessionId,
    ) = record(
        level = TrackerLevel.FATAL,
        feature = feature,
        event = event,
        message = message,
        sessionId = sessionId,
        details = details,
        throwable = throwable,
        notifyIfError = true,
    )

    fun installCrashHandler() {
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { recordUncaughtCrashSync(thread.name, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    internal fun recordUncaughtCrashSync(threadName: String, throwable: Throwable) {
        val now = timeProvider()
        val recent = synchronized(lock) { buffer.toList().takeLast(25) }
        val crash = TrackerLastCrash(
            timestampMs = now,
            threadName = threadName.take(80),
            exceptionClass = throwable.javaClass.name,
            message = UniversalTrackerRedactor.redactText(throwable.message.orEmpty(), maxChars = 600),
            stackTrace = UniversalTrackerRedactor.redactThrowable(throwable, maxChars = 6_000),
            recentEvents = recent,
        )
        val fatalEvent = TrackerEvent(
            id = "$now-${seq.incrementAndGet()}",
            timestampMs = now,
            sessionId = processSessionId,
            level = TrackerLevel.FATAL,
            feature = TrackerFeature.APP,
            event = "uncaught_crash",
            message = "${crash.exceptionClass}: ${crash.message}".take(600),
            details = mapOf("thread" to crash.threadName),
            stackTrace = crash.stackTrace,
        )
        synchronized(lock) {
            lastCrash = crash
            buffer.addLast(fatalEvent)
            while (buffer.size > maxMemoryEvents) {
                buffer.removeFirst()
            }
            unreadIssues.incrementAndGet()
            runCatching {
                storageDir?.mkdirs()
                crashFile?.writeText(json.encodeToString(crash))
                appendEventToDisk(fatalEvent)
            }
        }
        publishSnapshot()
    }

    fun createHttpInterceptor(featureHint: TrackerFeature? = null): Interceptor = Interceptor { chain ->
        val req = chain.request()
        val startNs = System.nanoTime()
        val feature = featureHint ?: inferFeatureFromHost(req.url.host)
        val redactedUrl = UniversalTrackerRedactor.redactUrl(req.url.toString())
        val path = req.url.encodedPath
        try {
            val response: Response = chain.proceed(req)
            val durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            if (response.code >= 400) {
                val bodyPreview = runCatching {
                    response.peekBody(1_024L).string()
                }.getOrNull()
                error(
                    feature = feature,
                    event = "http_${response.code}",
                    message = "${req.method} $path -> HTTP ${response.code} (${durationMs}ms)",
                    durationMs = durationMs,
                    httpStatus = response.code,
                    details = mapOf(
                        "method" to req.method,
                        "host" to req.url.host,
                        "url" to redactedUrl,
                    ),
                    rawPreview = bodyPreview,
                    notifyIfError = response.code >= 500 || response.code == 401 || response.code == 403 || response.code == 429,
                )
            } else if (durationMs >= SLOW_REQUEST_THRESHOLD_MS) {
                warn(
                    feature = feature,
                    event = "http_slow",
                    message = "${req.method} $path lambat: ${durationMs}ms (HTTP ${response.code})",
                    durationMs = durationMs,
                    httpStatus = response.code,
                    details = mapOf(
                        "method" to req.method,
                        "host" to req.url.host,
                        "url" to redactedUrl,
                    ),
                )
            }
            response
        } catch (e: IOException) {
            val durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            error(
                feature = feature,
                event = "http_io_error",
                message = "${req.method} $path gagal jaringan: ${e.javaClass.simpleName} (${e.message.orEmpty()})",
                durationMs = durationMs,
                details = mapOf(
                    "method" to req.method,
                    "host" to req.url.host,
                    "url" to redactedUrl,
                ),
                throwable = e,
            )
            throw e
        }
    }

    fun markIssuesViewed() {
        unreadIssues.set(0)
        publishSnapshot()
    }

    fun clear() {
        synchronized(lock) {
            clearGeneration.incrementAndGet()
            while (writeChannel.tryReceive().getOrNull() != null) {
                // Drop queued pre-clear events so they cannot resurrect deleted logs.
            }
            buffer.clear()
            lastCrash = null
            unreadIssues.set(0)
            lastNotifyByKey.clear()
            runCatching { currentFile?.delete() }
            runCatching { backupFile?.delete() }
            runCatching { crashFile?.delete() }
        }
        publishSnapshot()
    }

    fun flushSyncForTesting() {
        while (true) {
            val next = writeChannel.tryReceive().getOrNull() ?: break
            runCatching { appendEventToDisk(next.event, next.generation) }
        }
        publishSnapshot()
    }

    fun buildReport(context: Context? = null): TrackerReport {
        val snap = _snapshot.value
        val env = context?.let { buildEnvironmentHeader(it) } ?: TrackerEnvironmentHeader(
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            generatedAtMs = timeProvider(),
        )
        return TrackerReport(
            schemaVersion = 1,
            environment = env,
            summary = snap.summary,
            lastCrash = snap.lastCrash,
            events = snap.events,
        )
    }

    fun exportReportJson(context: Context? = null): String {
        return prettyJson.encodeToString(buildReport(context))
    }

    fun exportSummaryText(context: Context? = null): String {
        val report = buildReport(context)
        val env = report.environment
        val sum = report.summary
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("=== Adam Studio Universal Tracker ===")
        sb.appendLine("Waktu: ${fmt.format(Date(env.generatedAtMs))}")
        sb.appendLine("App: ${env.versionName} (${env.versionCode}) • Android ${env.androidRelease} (API ${env.sdkInt}) • ${env.deviceModel}")
        sb.appendLine("Izin: Accessibility=${env.accessibilityEnabled} • Overlay=${env.overlayPermissionGranted} • Mic=${env.recordAudioGranted} • Notif=${env.postNotificationsGranted}")
        sb.appendLine("Total: ${sum.totalEvents} event | ERROR=${sum.errorCount} • FATAL=${sum.fatalCount} • WARN=${sum.warnCount} • UNKNOWN=${sum.unknownEventCount}")
        report.lastCrash?.let { c ->
            sb.appendLine("Crash Terakhir (${fmt.format(Date(c.timestampMs))}): ${c.exceptionClass}: ${c.message}")
        }
        val topIssues = report.events
            .asReversed()
            .filter { it.level == TrackerLevel.FATAL || it.level == TrackerLevel.ERROR || it.level == TrackerLevel.WARN }
            .take(15)
        if (topIssues.isNotEmpty()) {
            sb.appendLine("--- Isu Terbaru ---")
            for (ev in topIssues) {
                sb.appendLine("[${fmt.format(Date(ev.timestampMs))}] ${ev.level.label} ${ev.feature.label}/${ev.event}: ${ev.message}")
            }
        }
        return sb.toString().trim()
    }

    fun writeShareFile(context: Context): File {
        val shareDir = File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }
        shareDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(4)
            ?.forEach { runCatching { it.delete() } }

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(timeProvider()))
        val file = File(shareDir, "adam-studio-tracker-$stamp.json")
        file.writeText(exportReportJson(context), Charsets.UTF_8)
        return file
    }

    private fun buildEnvironmentHeader(context: Context): TrackerEnvironmentHeader {
        val pm = context.packageManager
        val pkg = context.packageName
        val pInfo = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
        val versionName = pInfo?.versionName.orEmpty()
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pInfo?.longVersionCode ?: 0L
        } else {
            @Suppress("DEPRECATION")
            (pInfo?.versionCode ?: 0).toLong()
        }
        val accessibility = runCatching { LiveDeviceControlBridge.isAccessibilityEnabled(context) }.getOrDefault(false)
        val overlay = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val recordAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val postNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return TrackerEnvironmentHeader(
            appName = "Adam Studio",
            packageName = pkg,
            versionName = versionName,
            versionCode = versionCode,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            accessibilityEnabled = accessibility,
            overlayPermissionGranted = overlay,
            recordAudioGranted = recordAudio,
            postNotificationsGranted = postNotif,
            generatedAtMs = timeProvider(),
        )
    }

    private fun appendEventToDisk(event: TrackerEvent, expectedGeneration: Long? = null) {
        val dir = storageDir ?: return
        val file = currentFile ?: return
        val backup = backupFile ?: return
        synchronized(lock) {
            if (expectedGeneration != null && expectedGeneration != clearGeneration.get()) {
                return
            }
            if (!dir.exists()) dir.mkdirs()
            val line = json.encodeToString(event) + "\n"
            val lineBytes = line.toByteArray(Charsets.UTF_8)
            if (file.exists() && file.length() + lineBytes.size > maxFileBytes) {
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
            file.appendText(line, Charsets.UTF_8)
        }
    }

    private fun loadFromDiskLocked() {
        val loaded = ArrayDeque<TrackerEvent>(maxMemoryEvents)
        val filesToRead = listOfNotNull(backupFile, currentFile).filter { it.exists() }
        for (file in filesToRead) {
            runCatching {
                file.useLines(Charsets.UTF_8) { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        runCatching { json.decodeFromString<TrackerEvent>(line) }.getOrNull()?.let { ev ->
                            loaded.addLast(ev)
                            while (loaded.size > maxMemoryEvents) {
                                loaded.removeFirst()
                            }
                        }
                    }
                }
            }
        }
        buffer.clear()
        buffer.addAll(loaded)
        lastCrash = crashFile?.takeIf { it.exists() }?.let { file ->
            runCatching { json.decodeFromString<TrackerLastCrash>(file.readText(Charsets.UTF_8)) }.getOrNull()
        }
    }

    private fun publishSnapshot() {
        val eventsCopy: List<TrackerEvent>
        val crashCopy: TrackerLastCrash?
        val diskBytes: Long
        synchronized(lock) {
            eventsCopy = buffer.toList()
            crashCopy = lastCrash
            diskBytes = (currentFile?.takeIf { it.exists() }?.length() ?: 0L) +
                (backupFile?.takeIf { it.exists() }?.length() ?: 0L) +
                (crashFile?.takeIf { it.exists() }?.length() ?: 0L)
        }
        var infoCount = 0
        var warnCount = 0
        var errorCount = 0
        var fatalCount = 0
        var unknownCount = 0
        val byFeature = LinkedHashMap<String, Int>()
        for (ev in eventsCopy) {
            when (ev.level) {
                TrackerLevel.INFO -> infoCount++
                TrackerLevel.WARN -> warnCount++
                TrackerLevel.ERROR -> errorCount++
                TrackerLevel.FATAL -> fatalCount++
            }
            if (ev.event.contains("unknown", ignoreCase = true) || ev.event.startsWith("unk_")) {
                unknownCount++
            }
            byFeature[ev.feature.name] = (byFeature[ev.feature.name] ?: 0) + 1
        }
        val summary = TrackerSummary(
            totalEvents = eventsCopy.size,
            infoCount = infoCount,
            warnCount = warnCount,
            errorCount = errorCount,
            fatalCount = fatalCount,
            unknownEventCount = unknownCount,
            unreadIssueCount = unreadIssues.get(),
            byFeature = byFeature,
        )
        _snapshot.value = TrackerSnapshot(
            events = eventsCopy,
            summary = summary,
            lastCrash = crashCopy,
            diskSizeBytes = diskBytes,
        )
    }

    private fun maybeNotifyError(event: TrackerEvent) {
        val cb = onErrorNotified ?: return
        val key = "${event.feature.name}:${event.event}"
        val now = timeProvider()
        val prev = lastNotifyByKey[key]
        if (prev != null && now - prev < errorNotifyThrottleMs) return
        lastNotifyByKey[key] = now
        runCatching { cb(event) }
    }

    private fun isIssueEvent(event: TrackerEvent): Boolean {
        return event.level == TrackerLevel.ERROR ||
            event.level == TrackerLevel.FATAL ||
            event.event.contains("unknown", ignoreCase = true) ||
            event.event.startsWith("unk_")
    }

    private fun inferFeatureFromHost(host: String): TrackerFeature {
        val h = host.lowercase(Locale.ROOT)
        return when {
            "generativelanguage.googleapis.com" in h -> TrackerFeature.CHAT
            "api.github.com" in h || "github.com" in h -> TrackerFeature.GIT
            "daytona" in h -> TrackerFeature.DAYTONA
            else -> TrackerFeature.NETWORK
        }
    }

    companion object {
        const val DEFAULT_MAX_FILE_BYTES: Long = 2L * 1024L * 1024L
        const val DEFAULT_MAX_MEMORY_EVENTS: Int = 2_000
        const val DEFAULT_ERROR_NOTIFY_THROTTLE_MS: Long = 10_000L
        const val SLOW_REQUEST_THRESHOLD_MS: Long = 3_000L

        internal const val TRACKER_DIR_NAME = "universal_tracker"
        internal const val SHARE_DIR_NAME = "universal_tracker"
        internal const val EVENTS_FILE_NAME = "tracker_events.jsonl"
        internal const val EVENTS_BACKUP_FILE_NAME = "tracker_events.1.jsonl"
        internal const val CRASH_FILE_NAME = "tracker_last_crash.json"

        @Volatile
        var shared: UniversalTracker = UniversalTracker(storageDir = null)
            private set

        fun install(context: Context): UniversalTracker {
            val existing = shared
            if (existing.storageDir != null) {
                existing.installCrashHandler()
                return existing
            }
            return synchronized(this) {
                if (shared.storageDir != null) {
                    shared.installCrashHandler()
                    shared
                } else {
                    val dir = File(context.applicationContext.filesDir, TRACKER_DIR_NAME)
                    UniversalTracker(storageDir = dir).also {
                        it.installCrashHandler()
                        shared = it
                    }
                }
            }
        }
    }
}
