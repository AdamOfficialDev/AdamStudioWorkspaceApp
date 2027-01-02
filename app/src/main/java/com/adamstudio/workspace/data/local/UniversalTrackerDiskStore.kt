package com.adamstudio.workspace.data.local

import android.content.Context
import com.adamstudio.workspace.data.model.TrackerEvent
import com.adamstudio.workspace.data.model.TrackerLastCrash
import com.adamstudio.workspace.data.model.TrackerMetaState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

internal data class LoadedTrackerState(
    val events: List<TrackerEvent>,
    val lastCrash: TrackerLastCrash?,
    val meta: TrackerMetaState,
)

/**
 * Handles bounded JSONL persistence, rotation, metadata, and share-file output for UniversalTracker.
 * Keeps cached byte sizes in memory so caller threads never execute filesystem stat() syscalls.
 */
internal class UniversalTrackerDiskStore(
    val storageDir: File?,
    private val maxFileBytes: Long,
    private val maxMemoryEvents: Int,
    private val json: Json,
) {
    private val ioLock = Any()

    @Volatile
    private var currentBytes: Long = 0L

    @Volatile
    private var backupBytes: Long = 0L

    @Volatile
    private var crashBytes: Long = 0L

    @Volatile
    private var metaBytes: Long = 0L

    private var lastPersistedMetaRevision: Long = 0L

    private val currentFile: File? get() = storageDir?.let { File(it, UniversalTracker.EVENTS_FILE_NAME) }
    private val backupFile: File? get() = storageDir?.let { File(it, UniversalTracker.EVENTS_BACKUP_FILE_NAME) }
    private val crashFile: File? get() = storageDir?.let { File(it, UniversalTracker.CRASH_FILE_NAME) }
    private val metaFile: File? get() = storageDir?.let { File(it, UniversalTracker.META_FILE_NAME) }

    fun estimatedTotalBytes(): Long = currentBytes + backupBytes + crashBytes + metaBytes

    fun loadAll(): LoadedTrackerState {
        val dir = storageDir ?: return LoadedTrackerState(emptyList(), null, TrackerMetaState())
        synchronized(ioLock) {
            runCatching { if (!dir.exists()) dir.mkdirs() }
            val loaded = ArrayDeque<TrackerEvent>(maxMemoryEvents.coerceAtLeast(16))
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
            val crash = crashFile?.takeIf { it.exists() }?.let { file ->
                runCatching { json.decodeFromString<TrackerLastCrash>(file.readText(Charsets.UTF_8)) }.getOrNull()
            }
            val meta = metaFile?.takeIf { it.exists() }?.let { file ->
                runCatching { json.decodeFromString<TrackerMetaState>(file.readText(Charsets.UTF_8)) }.getOrNull()
            } ?: TrackerMetaState(
                unreadIssueCount = if (crash != null) 1 else 0,
                hasUnviewedCrash = crash != null,
                droppedEventsCount = 0L,
            )
            refreshCachedSizesLocked()
            return LoadedTrackerState(
                events = loaded.toList(),
                lastCrash = crash,
                meta = meta,
            )
        }
    }

    fun appendBatch(events: List<TrackerEvent>) {
        if (events.isEmpty()) return
        val dir = storageDir ?: return
        val file = currentFile ?: return
        val backup = backupFile ?: return
        synchronized(ioLock) {
            if (!dir.exists()) dir.mkdirs()
            var existingLen = if (file.exists()) file.length() else 0L
            val chunk = java.io.ByteArrayOutputStream((events.size * 180).coerceAtMost(64 * 1024))
            var pendingLen = 0L

            fun flushChunk() {
                if (chunk.size() == 0) return
                val bytes = chunk.toByteArray()
                file.appendBytes(bytes)
                existingLen += bytes.size
                chunk.reset()
                pendingLen = 0L
            }

            for (ev in events) {
                val lineBytes = runCatching { (json.encodeToString(ev) + "\n").toByteArray(Charsets.UTF_8) }.getOrNull()
                    ?: continue
                if (existingLen + pendingLen > 0L && existingLen + pendingLen + lineBytes.size > maxFileBytes) {
                    flushChunk()
                    rotateLocked(file, backup)
                    existingLen = 0L
                }
                chunk.write(lineBytes)
                pendingLen += lineBytes.size
            }
            flushChunk()
            currentBytes = existingLen.coerceAtLeast(if (file.exists()) file.length() else 0L)
        }
    }

    fun writeCrashSync(
        crash: TrackerLastCrash,
        fatalEvent: TrackerEvent,
        meta: TrackerMetaState,
        metaRevision: Long = Long.MAX_VALUE,
    ) {
        val dir = storageDir ?: return
        val file = currentFile ?: return
        val backup = backupFile ?: return
        synchronized(ioLock) {
            if (!dir.exists()) dir.mkdirs()
            runCatching {
                val crashBytesArr = json.encodeToString(crash).toByteArray(Charsets.UTF_8)
                crashFile?.writeBytes(crashBytesArr)
                crashBytes = crashBytesArr.size.toLong()
            }
            if (metaRevision >= lastPersistedMetaRevision) {
                runCatching {
                    val metaBytesArr = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
                    metaFile?.writeBytes(metaBytesArr)
                    metaBytes = metaBytesArr.size.toLong()
                    lastPersistedMetaRevision = metaRevision
                }
            }
            runCatching {
                val lineBytes = (json.encodeToString(fatalEvent) + "\n").toByteArray(Charsets.UTF_8)
                val existingLen = if (file.exists()) file.length() else 0L
                if (existingLen > 0L && existingLen + lineBytes.size > maxFileBytes) {
                    rotateLocked(file, backup)
                }
                file.appendBytes(lineBytes)
                currentBytes = (currentBytes + lineBytes.size).coerceAtLeast(file.length())
            }
        }
    }

    fun writeCrashMetaOnly(
        crash: TrackerLastCrash,
        meta: TrackerMetaState,
        metaRevision: Long = Long.MAX_VALUE,
    ) {
        val dir = storageDir ?: return
        synchronized(ioLock) {
            if (!dir.exists()) dir.mkdirs()
            runCatching {
                val crashBytesArr = json.encodeToString(crash).toByteArray(Charsets.UTF_8)
                crashFile?.writeBytes(crashBytesArr)
                crashBytes = crashBytesArr.size.toLong()
            }
            if (metaRevision >= lastPersistedMetaRevision) {
                runCatching {
                    val metaBytesArr = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
                    val tmp = File(dir, "${UniversalTracker.META_FILE_NAME}.tmp")
                    tmp.writeBytes(metaBytesArr)
                    if (!tmp.renameTo(metaFile ?: return@runCatching)) {
                        metaFile?.writeBytes(metaBytesArr)
                        runCatching { tmp.delete() }
                    }
                    metaBytes = metaBytesArr.size.toLong()
                    lastPersistedMetaRevision = metaRevision
                }
            }
        }
    }

    fun writeMeta(meta: TrackerMetaState, revision: Long = Long.MAX_VALUE) {
        val dir = storageDir ?: return
        val file = metaFile ?: return
        synchronized(ioLock) {
            if (revision < lastPersistedMetaRevision) return
            if (!dir.exists()) dir.mkdirs()
            val bytes = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
            val tmp = File(dir, "${UniversalTracker.META_FILE_NAME}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                runCatching { tmp.delete() }
            }
            metaBytes = bytes.size.toLong()
            lastPersistedMetaRevision = revision
        }
    }

    fun deleteAll() {
        synchronized(ioLock) {
            runCatching { currentFile?.delete() }
            runCatching { backupFile?.delete() }
            runCatching { crashFile?.delete() }
            runCatching { metaFile?.delete() }
            currentBytes = 0L
            backupBytes = 0L
            crashBytes = 0L
            metaBytes = 0L
            lastPersistedMetaRevision = 0L
        }
    }

    private fun rotateLocked(file: File, backup: File) {
        if (backup.exists()) {
            runCatching { backup.delete() }
        }
        val renamed = runCatching { file.renameTo(backup) }.getOrDefault(false)
        if (renamed) {
            backupBytes = if (backup.exists()) backup.length() else 0L
            currentBytes = 0L
            return
        }
        // Fallback for OEM filesystems where renameTo fails: copy then truncate so size stays strictly bounded.
        val copied = runCatching {
            file.copyTo(backup, overwrite = true)
            true
        }.getOrDefault(false)
        if (copied) {
            backupBytes = if (backup.exists()) backup.length() else 0L
        }
        runCatching { file.writeBytes(ByteArray(0)) }
        currentBytes = 0L
    }

    private fun refreshCachedSizesLocked() {
        currentBytes = currentFile?.takeIf { it.exists() }?.length() ?: 0L
        backupBytes = backupFile?.takeIf { it.exists() }?.length() ?: 0L
        crashBytes = crashFile?.takeIf { it.exists() }?.length() ?: 0L
        metaBytes = metaFile?.takeIf { it.exists() }?.length() ?: 0L
    }

    companion object {
        private val shareSeq = AtomicLong(0L)
        private val shareStampFormat = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
        }

        fun writeShareFile(context: Context, jsonContent: String, timestampMs: Long): File {
            val shareDir = File(context.cacheDir, UniversalTracker.SHARE_DIR_NAME).apply { mkdirs() }
            shareDir.listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(4)
                ?.forEach { runCatching { it.delete() } }

            val stamp = shareStampFormat.get()?.format(Date(timestampMs)) ?: timestampMs.toString()
            val seq = shareSeq.incrementAndGet()
            var candidate = File(shareDir, "adam-studio-tracker-$stamp.json")
            if (candidate.exists()) {
                candidate = File(shareDir, "adam-studio-tracker-$stamp-$seq.json")
            }
            candidate.writeText(jsonContent, Charsets.UTF_8)
            return candidate
        }
    }
}
