package com.adamstudio.workspace.data.local

import android.content.Context
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLastCrash
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerMetaState
import com.adamstudio.workspace.data.model.TrackerReport
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.data.model.TrackerSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, non-blocking, secret-redacted local black-box flight recorder for Adam Studio.
 */
class UniversalTracker(
    val storageDir: File? = null,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxMemoryEvents: Int = DEFAULT_MAX_MEMORY_EVENTS,
    private val errorNotifyThrottleMs: Long = DEFAULT_ERROR_NOTIFY_THROTTLE_MS,
    private val writeChannelCapacity: Int = DEFAULT_WRITE_CHANNEL_CAPACITY,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val loadAsync: Boolean = false,
) {
    /**
     * Request tag instructing [createHttpInterceptor] to skip logging HTTP 4xx/5xx errors
     * when the caller already logs a richer domain-specific error for that same request.
     */
    object SkipHttpErrorLogTag

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val diskStore = UniversalTrackerDiskStore(
        storageDir = storageDir,
        maxFileBytes = maxFileBytes,
        maxMemoryEvents = maxMemoryEvents,
        json = json,
    )

    private val lock = Any()
    private val buffer = ArrayDeque<TrackerEvent>(maxMemoryEvents.coerceAtLeast(16))

    // Incremental O(1) summary counters kept strictly in sync with buffer inside [lock].
    private var infoCount = 0
    private var warnCount = 0
    private var errorCount = 0
    private var fatalCount = 0
    private var unknownCount = 0
    private val byFeature = LinkedHashMap<String, Int>()

    private val unreadIssues = AtomicInteger(0)
    private val hasUnviewedCrash = AtomicBoolean(false)
    private val droppedEvents = AtomicLong(0L)
    private val lastProcessedExitTimestamp = AtomicLong(0L)
    private val lastNotifyByKey = ConcurrentHashMap<String, Long>()
    private val seq = AtomicLong(0L)
    private val requestSeq = AtomicLong(0L)
    private val crashHandlerInstalled = AtomicBoolean(false)
    private val exitInspectionStarted = AtomicBoolean(false)
    private val processSessionId: String = UUID.randomUUID().toString().take(8)
    private val clearGeneration = AtomicLong(0L)
    private val pendingClearGeneration = AtomicLong(0L)
    private val issuesViewedGeneration = AtomicLong(0L)
    private val metaRevision = AtomicLong(0L)
    private val pendingQueueDepth = AtomicInteger(0)

    @Volatile
    private var initialLoadJob: Job? = null

    private var lastCrash: TrackerLastCrash? = null

    private val _snapshot = MutableStateFlow(TrackerSnapshot())
    val snapshot: StateFlow<TrackerSnapshot> = _snapshot.asStateFlow()

    /**
     * Invoked synchronously on whichever thread records an ERROR/FATAL event.
     * Implementations MUST be thread-safe and non-blocking (e.g. updating a MutableStateFlow).
     */
    @Volatile
    var onErrorNotified: ((TrackerEvent) -> Unit)? = null

    private sealed class WriteCommand {
        data class AppendEvent(val generation: Long, val event: TrackerEvent) : WriteCommand()
        data class PersistMeta(val generation: Long, val revision: Long, val meta: TrackerMetaState) : WriteCommand()
        data class DeleteAll(val generation: Long) : WriteCommand()
        data class Flush(val done: CompletableDeferred<Unit>) : WriteCommand()
    }

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeChannel = Channel<WriteCommand>(
        capacity = writeChannelCapacity.coerceAtLeast(8),
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        if (storageDir != null) {
            if (loadAsync) {
                startWriterLoop()
                val startGen = clearGeneration.get()
                val startViewedGen = issuesViewedGeneration.get()
                initialLoadJob = writeScope.launch {
                    loadFromDiskAsync(startGen, startViewedGen)
                }
            } else {
                loadFromDiskSync()
                startWriterLoop()
            }
        }
        publishSnapshot()
    }

    private fun loadFromDiskSync() {
        runCatching {
            val loaded = diskStore.loadAll()
            synchronized(lock) {
                buffer.clear()
                resetCountersLocked()
                for (ev in loaded.events) {
                    addToBufferLocked(ev)
                }
                lastCrash = loaded.lastCrash
                unreadIssues.set(loaded.meta.unreadIssueCount.coerceAtLeast(0))
                hasUnviewedCrash.set(loaded.meta.hasUnviewedCrash)
                droppedEvents.set(loaded.meta.droppedEventsCount.coerceAtLeast(0L))
                lastProcessedExitTimestamp.set(loaded.meta.lastProcessedExitTimestampMs.coerceAtLeast(0L))
            }
        }
    }

    private fun loadFromDiskAsync(startGen: Long, startViewedGen: Long) {
        val loaded = runCatching { diskStore.loadAll() }.getOrNull() ?: return
        synchronized(lock) {
            if (clearGeneration.get() != startGen) return
            val liveEvents = buffer.toList()
            val liveIds = liveEvents.mapTo(HashSet()) { it.id }
            buffer.clear()
            resetCountersLocked()
            for (ev in loaded.events) {
                if (!liveIds.contains(ev.id)) {
                    addToBufferLocked(ev)
                }
            }
            for (ev in liveEvents) {
                addToBufferLocked(ev)
            }
            if (lastCrash == null && loaded.lastCrash != null) {
                lastCrash = loaded.lastCrash
            }
            if (issuesViewedGeneration.get() == startViewedGen) {
                unreadIssues.addAndGet(loaded.meta.unreadIssueCount.coerceAtLeast(0))
                if (loaded.meta.hasUnviewedCrash) hasUnviewedCrash.set(true)
            }
            droppedEvents.addAndGet(loaded.meta.droppedEventsCount.coerceAtLeast(0L))
            val loadedExitTs = loaded.meta.lastProcessedExitTimestampMs.coerceAtLeast(0L)
            if (loadedExitTs > lastProcessedExitTimestamp.get()) {
                lastProcessedExitTimestamp.set(loadedExitTs)
            }
        }
        publishSnapshot()
    }

    private fun startWriterLoop() {
        writeScope.launch {
            val batch = ArrayList<TrackerEvent>(WRITE_BATCH_MAX_SIZE)
            var currentBatchGen: Long? = null
            var pendingMeta: WriteCommand.PersistMeta? = null
            var lastProcessedClearGen = 0L

            fun applyPendingClearIfNeeded(targetGen: Long = 0L) {
                val effectiveTarget = maxOf(targetGen, pendingClearGeneration.get())
                if (effectiveTarget > lastProcessedClearGen) {
                    batch.clear()
                    currentBatchGen = null
                    pendingMeta = null
                    runCatching { diskStore.deleteAll() }
                    lastProcessedClearGen = effectiveTarget
                }
            }

            fun flushBatch() {
                if (batch.isEmpty()) return
                val gen = currentBatchGen
                if (gen == null || gen == clearGeneration.get()) {
                    runCatching { diskStore.appendBatch(batch) }
                }
                batch.clear()
                currentBatchGen = null
            }

            fun flushMeta() {
                val m = pendingMeta ?: return
                pendingMeta = null
                if (m.generation == clearGeneration.get()) {
                    runCatching { diskStore.writeMeta(m.meta, m.revision) }
                }
            }

            for (first in writeChannel) {
                pendingQueueDepth.updateAndGet { (it - 1).coerceAtLeast(0) }
                var flushWaiter: CompletableDeferred<Unit>? = null

                fun handle(cmd: WriteCommand) {
                    when (cmd) {
                        is WriteCommand.DeleteAll -> {
                            applyPendingClearIfNeeded(cmd.generation)
                        }
                        is WriteCommand.AppendEvent -> {
                            applyPendingClearIfNeeded()
                            if (cmd.generation == clearGeneration.get() && cmd.generation >= lastProcessedClearGen) {
                                if (currentBatchGen != null && currentBatchGen != cmd.generation) {
                                    flushBatch()
                                }
                                currentBatchGen = cmd.generation
                                batch.add(cmd.event)
                                if (batch.size >= WRITE_BATCH_MAX_SIZE) {
                                    flushBatch()
                                }
                            }
                        }
                        is WriteCommand.PersistMeta -> {
                            applyPendingClearIfNeeded()
                            if (cmd.generation == clearGeneration.get() && cmd.generation >= lastProcessedClearGen) {
                                pendingMeta = cmd
                            }
                        }
                        is WriteCommand.Flush -> {
                            applyPendingClearIfNeeded()
                            flushBatch()
                            flushMeta()
                            cmd.done.complete(Unit)
                        }
                    }
                }

                handle(first)
                if (first !is WriteCommand.Flush) {
                    var drained = 1
                    while (drained < WRITE_BATCH_MAX_SIZE) {
                        val next = writeChannel.tryReceive().getOrNull() ?: break
                        pendingQueueDepth.updateAndGet { (it - 1).coerceAtLeast(0) }
                        if (next is WriteCommand.Flush) {
                            flushWaiter = next.done
                            break
                        }
                        handle(next)
                        drained++
                    }
                    applyPendingClearIfNeeded()
                    flushBatch()
                    flushMeta()
                    if (flushWaiter != null) {
                        flushWaiter.complete(Unit)
                    }
                }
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
        requestId: String? = null,
        notifyIfError: Boolean = true,
    ): TrackerEvent {
        return try {
            val now = timeProvider()
            val id = "$now-${seq.incrementAndGet()}"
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
                requestId = requestId?.takeIf { it.isNotBlank() }?.take(32),
            )
            val isIssue = isIssueEvent(sanitized)
            var metaToPersist: Pair<Long, TrackerMetaState>? = null
            val writeGen: Long
            synchronized(lock) {
                addToBufferLocked(sanitized)
                writeGen = clearGeneration.get()
                if (isIssue) {
                    unreadIssues.incrementAndGet()
                    if (level == TrackerLevel.FATAL) hasUnviewedCrash.set(true)
                    metaToPersist = metaRevision.incrementAndGet() to currentMetaStateLocked()
                }
            }
            if (storageDir != null) {
                enqueueWrite(WriteCommand.AppendEvent(writeGen, sanitized))
                metaToPersist?.let { (rev, meta) ->
                    enqueueWrite(WriteCommand.PersistMeta(writeGen, rev, meta))
                }
            }
            publishSnapshot()
            if (notifyIfError && (level == TrackerLevel.ERROR || level == TrackerLevel.FATAL)) {
                maybeNotifyError(sanitized)
            }
            sanitized
        } catch (_: Throwable) {
            val now = runCatching { timeProvider() }.getOrDefault(0L)
            TrackerEvent(
                id = "$now-${seq.incrementAndGet()}",
                timestampMs = now,
                level = level,
                feature = feature,
                event = event.take(80),
                message = UniversalTrackerRedactor.redactText(message, maxChars = 300),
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
        requestId: String? = null,
    ) = record(
        level = TrackerLevel.INFO,
        feature = feature,
        event = event,
        message = message,
        sessionId = sessionId,
        durationMs = durationMs,
        httpStatus = httpStatus,
        details = details,
        requestId = requestId,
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
        requestId: String? = null,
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
        requestId = requestId,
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
        requestId: String? = null,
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
        requestId = requestId,
        notifyIfError = notifyIfError,
    )

    fun fatal(
        feature: TrackerFeature,
        event: String,
        message: String,
        throwable: Throwable? = null,
        details: Map<String, String> = emptyMap(),
        sessionId: String = processSessionId,
        requestId: String? = null,
    ) = record(
        level = TrackerLevel.FATAL,
        feature = feature,
        event = event,
        message = message,
        sessionId = sessionId,
        details = details,
        throwable = throwable,
        requestId = requestId,
        notifyIfError = true,
    )

    fun clearErrorListenerIfSame(listener: (TrackerEvent) -> Unit) {
        if (onErrorNotified === listener) {
            onErrorNotified = null
        }
    }

    fun installCrashHandler() {
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { recordUncaughtCrashSync(thread.name, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    internal fun recordUncaughtCrashSync(threadName: String, throwable: Throwable) {
        val now = runCatching { timeProvider() }.getOrDefault(0L)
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
        val meta: TrackerMetaState
        val rev: Long
        synchronized(lock) {
            lastCrash = crash
            addToBufferLocked(fatalEvent)
            unreadIssues.incrementAndGet()
            hasUnviewedCrash.set(true)
            rev = metaRevision.incrementAndGet()
            meta = currentMetaStateLocked()
        }
        runCatching { diskStore.writeCrashSync(crash, fatalEvent, meta, rev) }
        publishSnapshot()
    }

    fun createHttpInterceptor(
        featureHint: TrackerFeature? = null,
        slowThresholdMs: Long = defaultSlowThresholdFor(featureHint),
    ): Interceptor = Interceptor { chain ->
        val req = chain.request()
        val reqId = "r${requestSeq.incrementAndGet()}"
        val startNs = System.nanoTime()
        val feature = featureHint ?: inferFeatureFromHost(req.url.host)
        val redactedUrl = UniversalTrackerRedactor.redactUrl(req.url.toString())
        val path = req.url.encodedPath
        val skipHttpErrorLog = req.tag(SkipHttpErrorLogTag::class.java) != null
        try {
            val response: Response = chain.proceed(req)
            val durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            if (response.code >= 400 && !skipHttpErrorLog) {
                val resolvedContentType = response.header("Content-Type") ?: response.body?.contentType()?.toString()
                val bodyPreview = if (isTextualContentType(resolvedContentType)) {
                    runCatching { response.peekBody(1_024L).string() }.getOrNull()
                } else {
                    null
                }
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
                        "requestId" to reqId,
                    ),
                    rawPreview = bodyPreview,
                    requestId = reqId,
                    notifyIfError = response.code >= 500 || response.code == 401 || response.code == 403 || response.code == 429,
                )
            } else if (response.code < 400 && durationMs >= slowThresholdMs) {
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
                        "requestId" to reqId,
                    ),
                    requestId = reqId,
                )
            }
            response
        } catch (e: IOException) {
            if (!skipHttpErrorLog) {
                val durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                val isCanceled = runCatching { chain.call().isCanceled() }.getOrDefault(false) ||
                    e.message?.trim().equals("Canceled", ignoreCase = true) ||
                    e.message?.trim().equals("Cancelled", ignoreCase = true)
                if (isCanceled) {
                    info(
                        feature = feature,
                        event = "http_canceled",
                        message = "${req.method} $path dibatalkan",
                        durationMs = durationMs,
                        details = mapOf(
                            "method" to req.method,
                            "host" to req.url.host,
                            "url" to redactedUrl,
                            "requestId" to reqId,
                        ),
                        requestId = reqId,
                    )
                } else {
                    error(
                        feature = feature,
                        event = "http_io_error",
                        message = "${req.method} $path gagal jaringan: ${e.javaClass.simpleName} (${e.message.orEmpty()})",
                        durationMs = durationMs,
                        details = mapOf(
                            "method" to req.method,
                            "host" to req.url.host,
                            "url" to redactedUrl,
                            "requestId" to reqId,
                        ),
                        throwable = e,
                        requestId = reqId,
                    )
                }
            }
            throw e
        }
    }

    fun markIssuesViewed() {
        val gen: Long
        val rev: Long
        val meta: TrackerMetaState
        synchronized(lock) {
            issuesViewedGeneration.incrementAndGet()
            unreadIssues.set(0)
            hasUnviewedCrash.set(false)
            gen = clearGeneration.get()
            rev = metaRevision.incrementAndGet()
            meta = currentMetaStateLocked()
        }
        if (storageDir != null) {
            enqueueWrite(WriteCommand.PersistMeta(gen, rev, meta))
        }
        publishSnapshot()
    }

    fun clear() {
        val newGen: Long
        synchronized(lock) {
            newGen = clearGeneration.incrementAndGet()
            pendingClearGeneration.set(newGen)
            issuesViewedGeneration.incrementAndGet()
            metaRevision.set(0L)
            while (writeChannel.tryReceive().getOrNull() != null) {
                pendingQueueDepth.updateAndGet { (it - 1).coerceAtLeast(0) }
            }
            buffer.clear()
            resetCountersLocked()
            lastCrash = null
            unreadIssues.set(0)
            hasUnviewedCrash.set(false)
            droppedEvents.set(0L)
            lastNotifyByKey.clear()
        }
        if (storageDir != null) {
            enqueueWrite(WriteCommand.DeleteAll(newGen))
        }
        publishSnapshot()
    }

    fun flushSyncForTesting() {
        if (storageDir != null) {
            val done = CompletableDeferred<Unit>()
            runCatching {
                runBlocking {
                    withTimeoutOrNull(3_000L) {
                        initialLoadJob?.join()
                        writeChannel.send(WriteCommand.Flush(done))
                        done.await()
                    }
                }
            }
        }
        publishSnapshot()
    }

    fun buildReport(context: Context? = null): TrackerReport =
        UniversalTrackerExporter.buildReport(_snapshot.value, context, timeProvider())

    fun exportReportJson(context: Context? = null): String =
        UniversalTrackerExporter.exportReportJson(prettyJson, _snapshot.value, context, timeProvider())

    fun exportSummaryText(context: Context? = null): String =
        UniversalTrackerExporter.exportSummaryText(_snapshot.value, context, timeProvider())

    fun writeShareFile(context: Context): File =
        UniversalTrackerDiskStore.writeShareFile(context, exportReportJson(context), timeProvider())

    private fun enqueueWrite(cmd: WriteCommand) {
        val depth = pendingQueueDepth.incrementAndGet()
        val cap = writeChannelCapacity.coerceAtLeast(8)
        if (depth > cap && cmd is WriteCommand.AppendEvent) {
            droppedEvents.incrementAndGet()
            pendingQueueDepth.updateAndGet { it.coerceAtMost(cap) }
        }
        val res = writeChannel.trySend(cmd)
        if (!res.isSuccess) {
            pendingQueueDepth.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (cmd is WriteCommand.AppendEvent) {
                droppedEvents.incrementAndGet()
            }
        }
    }

    private fun addToBufferLocked(event: TrackerEvent) {
        buffer.addLast(event)
        incrementCountersLocked(event)
        while (buffer.size > maxMemoryEvents) {
            val removed = buffer.removeFirst()
            decrementCountersLocked(removed)
        }
    }

    private fun resetCountersLocked() {
        infoCount = 0
        warnCount = 0
        errorCount = 0
        fatalCount = 0
        unknownCount = 0
        byFeature.clear()
    }

    private fun incrementCountersLocked(ev: TrackerEvent) {
        when (ev.level) {
            TrackerLevel.INFO -> infoCount++
            TrackerLevel.WARN -> warnCount++
            TrackerLevel.ERROR -> errorCount++
            TrackerLevel.FATAL -> fatalCount++
        }
        if (isUnknownEvent(ev)) unknownCount++
        byFeature[ev.feature.name] = (byFeature[ev.feature.name] ?: 0) + 1
    }

    private fun decrementCountersLocked(ev: TrackerEvent) {
        when (ev.level) {
            TrackerLevel.INFO -> infoCount = (infoCount - 1).coerceAtLeast(0)
            TrackerLevel.WARN -> warnCount = (warnCount - 1).coerceAtLeast(0)
            TrackerLevel.ERROR -> errorCount = (errorCount - 1).coerceAtLeast(0)
            TrackerLevel.FATAL -> fatalCount = (fatalCount - 1).coerceAtLeast(0)
        }
        if (isUnknownEvent(ev)) unknownCount = (unknownCount - 1).coerceAtLeast(0)
        val next = (byFeature[ev.feature.name] ?: 1) - 1
        if (next <= 0) {
            byFeature.remove(ev.feature.name)
        } else {
            byFeature[ev.feature.name] = next
        }
    }

    private fun currentMetaStateLocked(): TrackerMetaState = TrackerMetaState(
        unreadIssueCount = unreadIssues.get().coerceAtLeast(0),
        hasUnviewedCrash = hasUnviewedCrash.get(),
        droppedEventsCount = droppedEvents.get().coerceAtLeast(0L),
        lastProcessedExitTimestampMs = lastProcessedExitTimestamp.get().coerceAtLeast(0L),
    )

    internal fun lastProcessedExitTimestampMs(): Long = lastProcessedExitTimestamp.get().coerceAtLeast(0L)

    internal fun updateLastProcessedExitTimestamp(timestampMs: Long) {
        if (timestampMs <= 0L) return
        val gen: Long
        val rev: Long
        val meta: TrackerMetaState
        synchronized(lock) {
            val prev = lastProcessedExitTimestamp.get()
            if (timestampMs <= prev) return
            lastProcessedExitTimestamp.set(timestampMs)
            gen = clearGeneration.get()
            rev = metaRevision.incrementAndGet()
            meta = currentMetaStateLocked()
        }
        if (storageDir != null) {
            enqueueWrite(WriteCommand.PersistMeta(gen, rev, meta))
        }
    }

    internal fun recordHistoricalExitEvent(
        timestampMs: Long,
        level: TrackerLevel,
        event: String,
        message: String,
        details: Map<String, String> = emptyMap(),
        stackTrace: String? = null,
    ): TrackerEvent {
        val sanitized = TrackerEvent(
            id = "$timestampMs-${seq.incrementAndGet()}",
            timestampMs = timestampMs,
            sessionId = "prev-exit",
            level = level,
            feature = TrackerFeature.APP,
            event = event.take(80),
            message = UniversalTrackerRedactor.redactText(message, maxChars = 600),
            details = UniversalTrackerRedactor.redactDetails(details),
            stackTrace = stackTrace?.takeIf { it.isNotBlank() }?.let {
                UniversalTrackerRedactor.redactText(it, maxChars = UniversalTrackerExitReporter.MAX_ANR_TRACE_CHARS)
            },
        )
        val isIssue = isIssueEvent(sanitized)
        var metaToPersist: Pair<Long, TrackerMetaState>? = null
        val writeGen: Long
        synchronized(lock) {
            addToBufferLocked(sanitized)
            writeGen = clearGeneration.get()
            if (isIssue) {
                unreadIssues.incrementAndGet()
                if (level == TrackerLevel.FATAL) hasUnviewedCrash.set(true)
                metaToPersist = metaRevision.incrementAndGet() to currentMetaStateLocked()
            }
        }
        if (storageDir != null) {
            enqueueWrite(WriteCommand.AppendEvent(writeGen, sanitized))
            metaToPersist?.let { (rev, meta) ->
                enqueueWrite(WriteCommand.PersistMeta(writeGen, rev, meta))
            }
        }
        publishSnapshot()
        return sanitized
    }

    internal fun recordFatalExitIfNewer(crash: TrackerLastCrash) {
        val meta: TrackerMetaState
        val rev: Long
        synchronized(lock) {
            val existing = lastCrash
            if (existing != null && existing.timestampMs > crash.timestampMs) return
            lastCrash = crash
            hasUnviewedCrash.set(true)
            rev = metaRevision.incrementAndGet()
            meta = currentMetaStateLocked()
        }
        runCatching { diskStore.writeCrashMetaOnly(crash, meta, rev) }
        publishSnapshot()
    }

    internal fun inspectHistoricalExitsAsync(context: Context) {
        if (!exitInspectionStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        writeScope.launch {
            runCatching {
                val records = UniversalTrackerExitReporter.queryHistoricalExits(appCtx)
                UniversalTrackerExitReporter.processRecords(this@UniversalTracker, records)
            }
        }
    }

    private fun publishSnapshot() {
        val eventsCopy: List<TrackerEvent>
        val crashCopy: TrackerLastCrash?
        val summary: TrackerSummary
        val unviewedCrash: Boolean
        synchronized(lock) {
            eventsCopy = buffer.toList()
            crashCopy = lastCrash
            unviewedCrash = hasUnviewedCrash.get()
            summary = TrackerSummary(
                totalEvents = eventsCopy.size,
                infoCount = infoCount,
                warnCount = warnCount,
                errorCount = errorCount,
                fatalCount = fatalCount,
                unknownEventCount = unknownCount,
                unreadIssueCount = unreadIssues.get().coerceAtLeast(0),
                droppedEventsCount = droppedEvents.get().coerceAtLeast(0L),
                byFeature = LinkedHashMap(byFeature),
            )
        }
        _snapshot.value = TrackerSnapshot(
            events = eventsCopy,
            summary = summary,
            lastCrash = crashCopy,
            diskSizeBytes = diskStore.estimatedTotalBytes(),
            hasUnviewedCrash = unviewedCrash,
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

    internal fun adoptPreInstallState(previous: UniversalTracker) {
        val prevSnap = previous.snapshot.value
        val prevListener = previous.onErrorNotified
        if (prevListener != null && onErrorNotified == null) {
            onErrorNotified = prevListener
        }
        if (prevSnap.events.isEmpty() && prevSnap.lastCrash == null && prevSnap.summary.unreadIssueCount == 0 && prevSnap.summary.droppedEventsCount == 0L) {
            return
        }
        val gen: Long
        val rev: Long
        val meta: TrackerMetaState
        synchronized(lock) {
            val existingIds = buffer.mapTo(HashSet()) { it.id }
            for (ev in prevSnap.events) {
                if (existingIds.add(ev.id)) {
                    addToBufferLocked(ev)
                }
            }
            if (lastCrash == null && prevSnap.lastCrash != null) {
                lastCrash = prevSnap.lastCrash
            }
            unreadIssues.addAndGet(prevSnap.summary.unreadIssueCount.coerceAtLeast(0))
            if (prevSnap.hasUnviewedCrash) hasUnviewedCrash.set(true)
            droppedEvents.addAndGet(prevSnap.summary.droppedEventsCount.coerceAtLeast(0L))
            val prevExitTs = previous.lastProcessedExitTimestampMs()
            if (prevExitTs > lastProcessedExitTimestamp.get()) {
                lastProcessedExitTimestamp.set(prevExitTs)
            }
            gen = clearGeneration.get()
            rev = metaRevision.incrementAndGet()
            meta = currentMetaStateLocked()
        }
        if (storageDir != null) {
            for (ev in prevSnap.events) {
                enqueueWrite(WriteCommand.AppendEvent(gen, ev))
            }
            enqueueWrite(WriteCommand.PersistMeta(gen, rev, meta))
        }
        publishSnapshot()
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

    private fun defaultSlowThresholdFor(feature: TrackerFeature?): Long = when (feature) {
        TrackerFeature.CHAT,
        TrackerFeature.DAYTONA,
        TrackerFeature.HOSTING,
        TrackerFeature.MCP,
        TrackerFeature.LIVE,
        -> SLOW_HEAVY_REQUEST_THRESHOLD_MS
        else -> SLOW_REQUEST_THRESHOLD_MS
    }

    companion object {
        const val DEFAULT_MAX_FILE_BYTES: Long = 2L * 1024L * 1024L
        const val DEFAULT_MAX_MEMORY_EVENTS: Int = 2_000
        const val DEFAULT_ERROR_NOTIFY_THROTTLE_MS: Long = 10_000L
        const val DEFAULT_WRITE_CHANNEL_CAPACITY: Int = 512
        const val WRITE_BATCH_MAX_SIZE: Int = 32
        const val SLOW_REQUEST_THRESHOLD_MS: Long = 3_000L
        const val SLOW_HEAVY_REQUEST_THRESHOLD_MS: Long = 15_000L

        internal const val TRACKER_DIR_NAME = "universal_tracker"
        internal const val SHARE_DIR_NAME = "universal_tracker"
        internal const val EVENTS_FILE_NAME = "tracker_events.jsonl"
        internal const val EVENTS_BACKUP_FILE_NAME = "tracker_events.1.jsonl"
        internal const val CRASH_FILE_NAME = "tracker_last_crash.json"
        internal const val META_FILE_NAME = "tracker_meta.json"

        @Volatile
        var shared: UniversalTracker = UniversalTracker(storageDir = null)
            private set

        fun isUnknownEvent(event: TrackerEvent): Boolean =
            event.event.contains("unknown", ignoreCase = true) || event.event.startsWith("unk_")

        fun isIssueEvent(event: TrackerEvent): Boolean =
            event.level == TrackerLevel.ERROR ||
                event.level == TrackerLevel.FATAL ||
                isUnknownEvent(event)

        fun isTextualContentType(contentType: String?): Boolean {
            if (contentType.isNullOrBlank()) return true
            val lower = contentType.lowercase(Locale.ROOT)
            return lower.startsWith("text/") ||
                "json" in lower ||
                "xml" in lower ||
                "javascript" in lower ||
                "form-urlencoded" in lower ||
                "event-stream" in lower
        }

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
                    val previous = shared
                    val dir = File(context.applicationContext.filesDir, TRACKER_DIR_NAME)
                    UniversalTracker(storageDir = dir, loadAsync = true).also { fresh ->
                        fresh.adoptPreInstallState(previous)
                        fresh.installCrashHandler()
                        shared = fresh
                        fresh.inspectHistoricalExitsAsync(context)
                    }
                }
            }
        }
    }
}
