package com.adamstudio.workspace.harness.live

import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, thread-safe ring-buffer telemetry for the Live visual-sync & device-control pipeline.
 *
 * Exposes real measured numbers (no guessing) for:
 * - Frame capture / JPEG encode latency, drops, sequence ID, and frame age.
 * - Accessibility IPC scan latency and privacy-skipped scan count.
 * - Tool execution latency and most recent guard block reason.
 */
class LivePipelineTelemetry(
    private val sampleWindowSize: Int = 64,
    private val clockFn: () -> Long = { System.currentTimeMillis() },
) {
    data class TelemetrySnapshot(
        val frameSeq: Long,
        val framesSent: Long,
        val framesDropped: Long,
        val lastFrameAtMs: Long,
        val lastFrameAgeMs: Long,
        val avgCaptureMs: Double,
        val avgEncodeMs: Double,
        val a11yScans: Long,
        val a11ySkippedSensitive: Long,
        val avgA11yIpcMs: Double,
        val toolsExecuted: Long,
        val toolsFailed: Long,
        val guardBlocks: Long,
        val avgToolLatencyMs: Double,
        val lastToolName: String,
        val lastGuardBlockReason: String,
        val inputTranscriptEvents: Long = 0L,
        val outputTranscriptEvents: Long = 0L,
        val toolCallsReceived: Long = 0L,
        val toolResultsSent: Long = 0L,
        val toolResultsFailed: Long = 0L,
        val unknownProtocolEvents: Long = 0L,
        val lastUnknownEventType: String = "",
        val lastToolCallName: String = "",
    ) {
        fun toCompactSummary(): String = buildString {
            append("frameSeq=").append(frameSeq)
            append(" sent=").append(framesSent)
            append(" drop=").append(framesDropped)
            if (lastFrameAtMs > 0L) append(" frameAgeMs=").append(lastFrameAgeMs)
            if (avgCaptureMs > 0.0) append(" avgCapMs=").append(formatOneDecimal(avgCaptureMs))
            if (avgEncodeMs > 0.0) append(" avgEncMs=").append(formatOneDecimal(avgEncodeMs))
            append(" a11y=").append(a11yScans)
            if (avgA11yIpcMs > 0.0) append(" avgA11yMs=").append(formatOneDecimal(avgA11yIpcMs))
            if (a11ySkippedSensitive > 0L) append(" privSkip=").append(a11ySkippedSensitive)
            append(" tools=").append(toolsExecuted)
            if (avgToolLatencyMs > 0.0) append(" avgToolMs=").append(formatOneDecimal(avgToolLatencyMs))
            if (guardBlocks > 0L) append(" blocks=").append(guardBlocks)
            if (lastGuardBlockReason.isNotBlank()) append(" lastBlock=").append(lastGuardBlockReason)
            if (inputTranscriptEvents > 0L || outputTranscriptEvents > 0L || toolCallsReceived > 0L || toolResultsFailed > 0L || unknownProtocolEvents > 0L) {
                append(" ").append(toCompactProtocolSummary())
            }
        }

        fun toCompactProtocolSummary(): String = buildString {
            append("in:").append(inputTranscriptEvents)
            append(" fn:").append(toolCallsReceived).append("→").append(toolResultsSent)
            if (toolResultsFailed > 0L) append(" fail:").append(toolResultsFailed)
            if (unknownProtocolEvents > 0L) {
                append(" unk:").append(unknownProtocolEvents)
                if (lastUnknownEventType.isNotBlank()) {
                    append("(").append(lastUnknownEventType.take(24)).append(")")
                }
            }
        }

        private fun formatOneDecimal(value: Double): String {
            val rounded = kotlin.math.round(value * 10.0) / 10.0
            return rounded.toString()
        }
    }

    private val lock = Any()
    private val safeWindow = sampleWindowSize.coerceIn(8, 256)
    private val captureSamples = LongRing(safeWindow)
    private val encodeSamples = LongRing(safeWindow)
    private val a11ySamples = LongRing(safeWindow)
    private val toolSamples = LongRing(safeWindow)

    private val frameSeqCounter = AtomicLong(0L)
    private val framesSentCounter = AtomicLong(0L)
    private val framesDroppedCounter = AtomicLong(0L)
    private val lastFrameAtMsRef = AtomicLong(0L)
    private val a11yScanCounter = AtomicLong(0L)
    private val a11ySkippedSensitiveCounter = AtomicLong(0L)
    private val toolsExecutedCounter = AtomicLong(0L)
    private val toolsFailedCounter = AtomicLong(0L)
    private val guardBlocksCounter = AtomicLong(0L)
    private val inputTranscriptCounter = AtomicLong(0L)
    private val outputTranscriptCounter = AtomicLong(0L)
    private val toolCallsReceivedCounter = AtomicLong(0L)
    private val toolResultsSentCounter = AtomicLong(0L)
    private val toolResultsFailedCounter = AtomicLong(0L)
    private val unknownProtocolEventsCounter = AtomicLong(0L)

    @Volatile
    private var lastToolName: String = ""

    @Volatile
    private var lastGuardBlockReason: String = ""

    @Volatile
    private var lastUnknownEventType: String = ""

    @Volatile
    private var lastToolCallName: String = ""

    fun recordFrameCapture(
        captureMs: Long,
        encodeMs: Long,
        sent: Boolean,
        nowMs: Long = clockFn(),
    ): Long {
        val safeCap = captureMs.coerceAtLeast(0L)
        val safeEnc = encodeMs.coerceAtLeast(0L)
        synchronized(lock) {
            captureSamples.add(safeCap)
            if (safeEnc > 0L) encodeSamples.add(safeEnc)
        }
        return if (sent) {
            val seq = frameSeqCounter.incrementAndGet()
            framesSentCounter.incrementAndGet()
            lastFrameAtMsRef.set(nowMs)
            seq
        } else {
            framesDroppedCounter.incrementAndGet()
            frameSeqCounter.get()
        }
    }

    fun recordA11yScan(
        ipcMs: Long,
        skippedSensitive: Boolean = false,
    ) {
        if (skippedSensitive) {
            a11ySkippedSensitiveCounter.incrementAndGet()
            return
        }
        a11yScanCounter.incrementAndGet()
        synchronized(lock) {
            a11ySamples.add(ipcMs.coerceAtLeast(0L))
        }
    }

    fun recordToolExecution(
        toolName: String,
        latencyMs: Long,
        ok: Boolean,
        blockedReason: String = "",
    ) {
        lastToolName = toolName.trim()
        toolsExecutedCounter.incrementAndGet()
        if (!ok) toolsFailedCounter.incrementAndGet()
        val cleanReason = blockedReason.trim()
        if (cleanReason.isNotEmpty()) {
            guardBlocksCounter.incrementAndGet()
            lastGuardBlockReason = cleanReason.take(64)
        }
        synchronized(lock) {
            toolSamples.add(latencyMs.coerceAtLeast(0L))
        }
    }

    fun recordInputTranscriptEvent() {
        inputTranscriptCounter.incrementAndGet()
    }

    fun recordOutputTranscriptEvent() {
        outputTranscriptCounter.incrementAndGet()
    }

    fun recordToolCallReceived(toolName: String, count: Int = 1) {
        val safeCount = count.coerceAtLeast(1).toLong()
        toolCallsReceivedCounter.addAndGet(safeCount)
        val clean = toolName.trim()
        if (clean.isNotEmpty()) {
            lastToolCallName = clean.take(48)
        }
    }

    fun recordToolResultDelivery(sent: Boolean) {
        if (sent) {
            toolResultsSentCounter.incrementAndGet()
        } else {
            toolResultsFailedCounter.incrementAndGet()
        }
    }

    fun recordUnknownProtocolEvent(eventType: String) {
        unknownProtocolEventsCounter.incrementAndGet()
        val clean = eventType.trim()
        if (clean.isNotEmpty()) {
            lastUnknownEventType = clean.take(48)
        }
    }

    fun currentFrameSeq(): Long = frameSeqCounter.get()

    fun currentFrameAgeMs(nowMs: Long = clockFn()): Long {
        val last = lastFrameAtMsRef.get()
        if (last <= 0L) return -1L
        return (nowMs - last).coerceAtLeast(0L)
    }

    fun snapshot(nowMs: Long = clockFn()): TelemetrySnapshot {
        val lastAt = lastFrameAtMsRef.get()
        val age = if (lastAt <= 0L) -1L else (nowMs - lastAt).coerceAtLeast(0L)
        val (avgCap, avgEnc, avgA11y, avgTool) = synchronized(lock) {
            Quad(
                captureSamples.average(),
                encodeSamples.average(),
                a11ySamples.average(),
                toolSamples.average(),
            )
        }
        return TelemetrySnapshot(
            frameSeq = frameSeqCounter.get(),
            framesSent = framesSentCounter.get(),
            framesDropped = framesDroppedCounter.get(),
            lastFrameAtMs = lastAt,
            lastFrameAgeMs = age,
            avgCaptureMs = avgCap,
            avgEncodeMs = avgEnc,
            a11yScans = a11yScanCounter.get(),
            a11ySkippedSensitive = a11ySkippedSensitiveCounter.get(),
            avgA11yIpcMs = avgA11y,
            toolsExecuted = toolsExecutedCounter.get(),
            toolsFailed = toolsFailedCounter.get(),
            guardBlocks = guardBlocksCounter.get(),
            avgToolLatencyMs = avgTool,
            lastToolName = lastToolName,
            lastGuardBlockReason = lastGuardBlockReason,
            inputTranscriptEvents = inputTranscriptCounter.get(),
            outputTranscriptEvents = outputTranscriptCounter.get(),
            toolCallsReceived = toolCallsReceivedCounter.get(),
            toolResultsSent = toolResultsSentCounter.get(),
            toolResultsFailed = toolResultsFailedCounter.get(),
            unknownProtocolEvents = unknownProtocolEventsCounter.get(),
            lastUnknownEventType = lastUnknownEventType,
            lastToolCallName = lastToolCallName,
        )
    }

    fun reset() {
        synchronized(lock) {
            captureSamples.clear()
            encodeSamples.clear()
            a11ySamples.clear()
            toolSamples.clear()
        }
        frameSeqCounter.set(0L)
        framesSentCounter.set(0L)
        framesDroppedCounter.set(0L)
        lastFrameAtMsRef.set(0L)
        a11yScanCounter.set(0L)
        a11ySkippedSensitiveCounter.set(0L)
        toolsExecutedCounter.set(0L)
        toolsFailedCounter.set(0L)
        guardBlocksCounter.set(0L)
        inputTranscriptCounter.set(0L)
        outputTranscriptCounter.set(0L)
        toolCallsReceivedCounter.set(0L)
        toolResultsSentCounter.set(0L)
        toolResultsFailedCounter.set(0L)
        unknownProtocolEventsCounter.set(0L)
        lastToolName = ""
        lastGuardBlockReason = ""
        lastUnknownEventType = ""
        lastToolCallName = ""
    }

    private data class Quad(val a: Double, val b: Double, val c: Double, val d: Double)

    private class LongRing(private val capacity: Int) {
        private val data = LongArray(capacity)
        private var head = 0
        private var count = 0

        fun add(value: Long) {
            data[head] = value
            head = (head + 1) % capacity
            if (count < capacity) count += 1
        }

        fun average(): Double {
            if (count == 0) return 0.0
            var sum = 0L
            for (i in 0 until count) sum += data[i]
            return sum.toDouble() / count.toDouble()
        }

        fun clear() {
            head = 0
            count = 0
        }
    }
}
