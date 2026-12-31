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

    @Volatile
    private var lastToolName: String = ""

    @Volatile
    private var lastGuardBlockReason: String = ""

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
        lastToolName = ""
        lastGuardBlockReason = ""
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
