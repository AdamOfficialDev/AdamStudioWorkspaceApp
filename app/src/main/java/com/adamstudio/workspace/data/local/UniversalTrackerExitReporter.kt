package com.adamstudio.workspace.data.local

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerFeature
import com.adamstudio.workspace.data.model.TrackerLastCrash
import com.adamstudio.workspace.data.model.TrackerLevel
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.abs

/**
 * Portable representation of Android 11+ [ApplicationExitInfo] so exit mapping,
 * redaction, and deduplication logic remain testable on JVM/Robolectric without API 30 shadows.
 */
internal data class HistoricalExitRecord(
    val timestampMs: Long,
    val pid: Int,
    val reason: Int,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val processName: String,
    val description: String?,
    val traceSnippet: String? = null,
)

internal data class ExitClassification(
    val level: TrackerLevel,
    val eventName: String,
    val reasonLabel: String,
    val shouldMarkCrashBanner: Boolean,
)

/**
 * Queries Android 11+ (API 30+) historical process exit reasons (ANR, native crash,
 * low-memory kill, abnormal signals, init failure, etc.) and records them safely
 * into [UniversalTracker] without blocking the main thread or crashing on OEM quirks.
 */
internal object UniversalTrackerExitReporter {
    const val MAX_EXIT_RESULTS: Int = 10
    const val MAX_ANR_TRACE_BYTES: Int = 16 * 1024
    const val MAX_ANR_TRACE_CHARS: Int = 4_000
    const val CRASH_DEDUP_WINDOW_MS: Long = 15_000L

    // Standard ApplicationExitInfo.REASON_* numeric constants for API-independent logic.
    const val REASON_UNKNOWN = 0
    const val REASON_EXIT_SELF = 1
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_INITIALIZATION_FAILURE = 7
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
    const val REASON_USER_REQUESTED = 10
    const val REASON_USER_STOPPED = 11
    const val REASON_DEPENDENCY_DIED = 12
    const val REASON_OTHER = 13
    const val REASON_FREEZER = 14
    const val REASON_PACKAGE_STATE_CHANGE = 15
    const val REASON_PACKAGE_UPDATED = 16

    // Fatal POSIX signals commonly seen with native crashes when reported via REASON_SIGNALED.
    private val FATAL_SIGNALS = setOf(4, 6, 7, 8, 11) // SIGILL, SIGABRT, SIGBUS, SIGFPE, SIGSEGV

    fun reasonLabel(reason: Int): String = when (reason) {
        REASON_EXIT_SELF -> "EXIT_SELF"
        REASON_SIGNALED -> "SIGNALED"
        REASON_LOW_MEMORY -> "LOW_MEMORY"
        REASON_CRASH -> "CRASH"
        REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        REASON_ANR -> "ANR"
        REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        REASON_USER_REQUESTED -> "USER_REQUESTED"
        REASON_USER_STOPPED -> "USER_STOPPED"
        REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        REASON_OTHER -> "OTHER"
        REASON_FREEZER -> "FREEZER"
        REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }

    fun classify(record: HistoricalExitRecord): ExitClassification {
        val label = reasonLabel(record.reason)
        return when (record.reason) {
            REASON_ANR -> ExitClassification(
                level = TrackerLevel.FATAL,
                eventName = "exit_anr",
                reasonLabel = label,
                shouldMarkCrashBanner = true,
            )
            REASON_CRASH_NATIVE -> ExitClassification(
                level = TrackerLevel.FATAL,
                eventName = "exit_crash_native",
                reasonLabel = label,
                shouldMarkCrashBanner = true,
            )
            REASON_CRASH -> ExitClassification(
                level = TrackerLevel.FATAL,
                eventName = "exit_crash_unrecorded",
                reasonLabel = label,
                shouldMarkCrashBanner = true,
            )
            REASON_INITIALIZATION_FAILURE -> ExitClassification(
                level = TrackerLevel.FATAL,
                eventName = "exit_init_failure",
                reasonLabel = label,
                shouldMarkCrashBanner = true,
            )
            REASON_SIGNALED -> {
                if (record.status in FATAL_SIGNALS) {
                    ExitClassification(
                        level = TrackerLevel.FATAL,
                        eventName = "exit_signaled_fatal",
                        reasonLabel = label,
                        shouldMarkCrashBanner = true,
                    )
                } else {
                    ExitClassification(
                        level = TrackerLevel.ERROR,
                        eventName = "exit_signaled",
                        reasonLabel = label,
                        shouldMarkCrashBanner = false,
                    )
                }
            }
            REASON_LOW_MEMORY -> ExitClassification(
                level = TrackerLevel.ERROR,
                eventName = "exit_low_memory",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_EXCESSIVE_RESOURCE_USAGE -> ExitClassification(
                level = TrackerLevel.ERROR,
                eventName = "exit_excessive_resource",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_DEPENDENCY_DIED -> ExitClassification(
                level = TrackerLevel.WARN,
                eventName = "exit_dependency_died",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_PERMISSION_CHANGE -> ExitClassification(
                level = TrackerLevel.WARN,
                eventName = "exit_permission_change",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_FREEZER -> ExitClassification(
                level = TrackerLevel.WARN,
                eventName = "exit_freezer",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_USER_REQUESTED -> ExitClassification(
                level = TrackerLevel.INFO,
                eventName = "exit_user_requested",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_EXIT_SELF -> ExitClassification(
                level = TrackerLevel.INFO,
                eventName = "exit_self",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_USER_STOPPED -> ExitClassification(
                level = TrackerLevel.INFO,
                eventName = "exit_user_stopped",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_PACKAGE_STATE_CHANGE -> ExitClassification(
                level = TrackerLevel.INFO,
                eventName = "exit_package_state_change",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            REASON_PACKAGE_UPDATED -> ExitClassification(
                level = TrackerLevel.INFO,
                eventName = "exit_package_updated",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
            else -> ExitClassification(
                level = TrackerLevel.WARN,
                eventName = "exit_${label.lowercase(Locale.ROOT)}",
                reasonLabel = label,
                shouldMarkCrashBanner = false,
            )
        }
    }

    /**
     * Reads at most [maxBytes] from an ANR text trace stream and redacts secrets before truncation.
     * Never throws; returns null when the stream is absent or empty.
     */
    fun readBoundedAnrTrace(
        stream: InputStream?,
        maxBytes: Int = MAX_ANR_TRACE_BYTES,
        maxChars: Int = MAX_ANR_TRACE_CHARS,
    ): String? {
        if (stream == null || maxBytes <= 0) return null
        return runCatching {
            stream.use { input ->
                val out = ByteArrayOutputStream(minOf(maxBytes, 4096))
                val buf = ByteArray(2048)
                var remaining = maxBytes
                while (remaining > 0) {
                    val toRead = minOf(buf.size, remaining)
                    val read = input.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
                val raw = out.toString(Charsets.UTF_8.name()).trim()
                if (raw.isEmpty()) null else UniversalTrackerRedactor.redactText(raw, maxChars = maxChars)
            }
        }.getOrNull()
    }

    fun queryHistoricalExits(
        context: Context,
        maxResults: Int = MAX_EXIT_RESULTS,
    ): List<HistoricalExitRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return emptyList()
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, maxResults)
            exits.mapNotNull { info -> toRecord(info) }
        }.getOrDefault(emptyList())
    }

    private fun toRecord(info: ApplicationExitInfo): HistoricalExitRecord? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            // Only ANR provides a UTF-8 text trace; CRASH_NATIVE returns a binary protobuf tombstone.
            val traceSnippet = if (info.reason == ApplicationExitInfo.REASON_ANR) {
                readBoundedAnrTrace(info.traceInputStream)
            } else {
                null
            }
            HistoricalExitRecord(
                timestampMs = info.timestamp,
                pid = info.pid,
                reason = info.reason,
                status = info.status,
                importance = info.importance,
                pssKb = info.pss,
                rssKb = info.rss,
                processName = info.processName.orEmpty(),
                description = info.description,
                traceSnippet = traceSnippet,
            )
        }.getOrNull()
    }

    /**
     * Ingests any historical exits newer than [UniversalTracker.lastProcessedExitTimestampMs].
     * Deduplicates REASON_CRASH against an already-recorded uncaught Kotlin/Java crash within ±15s.
     * Returns the number of new tracker events written.
     */
    fun processRecords(tracker: UniversalTracker, records: List<HistoricalExitRecord>): Int {
        if (records.isEmpty()) return 0
        val lastProcessed = tracker.lastProcessedExitTimestampMs()
        val pending = records
            .filter { it.timestampMs > 0L && it.timestampMs > lastProcessed }
            .sortedBy { it.timestampMs }
        if (pending.isEmpty()) return 0

        val existingCrashTs = tracker.snapshot.value.lastCrash?.timestampMs ?: 0L
        var maxTs = lastProcessed
        var recordedCount = 0

        for (record in pending) {
            if (record.timestampMs > maxTs) maxTs = record.timestampMs

            if (record.reason == REASON_CRASH &&
                existingCrashTs > 0L &&
                abs(record.timestampMs - existingCrashTs) <= CRASH_DEDUP_WINDOW_MS
            ) {
                continue
            }

            val classification = classify(record)
            val safeDesc = record.description
                ?.takeIf { it.isNotBlank() }
                ?.let { UniversalTrackerRedactor.redactText(it, maxChars = 400) }
            val message = buildMessage(classification, record, safeDesc)
            val details = buildMap {
                put("exitReason", classification.reasonLabel)
                put("reasonCode", record.reason.toString())
                put("status", record.status.toString())
                put("pid", record.pid.toString())
                put("importance", record.importance.toString())
                if (record.processName.isNotBlank()) {
                    put("process", record.processName.take(80))
                }
                if (record.pssKb > 0L) {
                    put("pssMb", String.format(Locale.US, "%.1f", record.pssKb / 1024.0))
                }
                if (record.rssKb > 0L) {
                    put("rssMb", String.format(Locale.US, "%.1f", record.rssKb / 1024.0))
                }
            }
            val safeTrace = record.traceSnippet
                ?.takeIf { it.isNotBlank() }
                ?.let { UniversalTrackerRedactor.redactText(it, maxChars = MAX_ANR_TRACE_CHARS) }

            tracker.recordHistoricalExitEvent(
                timestampMs = record.timestampMs,
                level = classification.level,
                event = classification.eventName,
                message = message,
                details = details,
                stackTrace = safeTrace,
            )
            recordedCount++

            if (classification.shouldMarkCrashBanner) {
                val recent: List<TrackerEvent> = tracker.snapshot.value.events.takeLast(25)
                val crashEntry = TrackerLastCrash(
                    timestampMs = record.timestampMs,
                    threadName = "system:${classification.reasonLabel.lowercase(Locale.ROOT)}",
                    exceptionClass = "ApplicationExitInfo.${classification.reasonLabel}",
                    message = message,
                    stackTrace = safeTrace
                        ?: "No text trace provided by Android for ${classification.reasonLabel} (status=${record.status}, pid=${record.pid}).",
                    recentEvents = recent,
                )
                tracker.recordFatalExitIfNewer(crashEntry)
            }
        }

        if (maxTs > lastProcessed) {
            tracker.updateLastProcessedExitTimestamp(maxTs)
        }
        return recordedCount
    }

    private fun buildMessage(
        classification: ExitClassification,
        record: HistoricalExitRecord,
        safeDesc: String?,
    ): String {
        val base = "Previous process exit: ${classification.reasonLabel} (status=${record.status})"
        return if (safeDesc != null) "$base — $safeDesc" else base
    }
}
