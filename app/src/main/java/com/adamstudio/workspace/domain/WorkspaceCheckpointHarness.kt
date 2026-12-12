package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.model.PersistedWorkspaceCheckpoint
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import org.json.JSONArray
import org.json.JSONObject

data class WorkspaceSnapshot(
    val id: String,
    val label: String,
    val createdAt: Long,
    val autoCreated: Boolean,
    val files: Map<String, WorkspaceFile>,
    val activePath: String,
    val entryPath: String,
)

data class CheckpointDiffSummary(
    val ok: Boolean,
    val targetId: String,
    val targetLabel: String,
    val addedPaths: List<String>,
    val modifiedPaths: List<String>,
    val deletedPaths: List<String>,
    val totalAddedLines: Int,
    val totalRemovedLines: Int,
    val fileDiffs: List<UnifiedFileDiff>,
    val truncatedFiles: Int = 0,
    val error: String? = null,
) {
    fun toJson(): JSONObject {
        val diffsArr = JSONArray().apply {
            fileDiffs.forEach { d ->
                put(
                    JSONObject()
                        .put("path", d.path)
                        .put("status", d.status)
                        .put("addedLines", d.addedLines)
                        .put("removedLines", d.removedLines)
                        .put("diffLines", JSONArray(d.diffLines))
                )
            }
        }
        val totalChanged = addedPaths.size + modifiedPaths.size + deletedPaths.size
        val summaryText = if (!ok) {
            error ?: "Gagal menghitung diff"
        } else if (totalChanged == 0) {
            "Tidak ada perubahan dibanding '$targetLabel'"
        } else {
            "$totalChanged file berubah (+$totalAddedLines/-$totalRemovedLines) vs '$targetLabel'"
        }
        return JSONObject()
            .put("ok", ok)
            .put("against", targetId)
            .put("label", targetLabel)
            .put("addedPaths", JSONArray(addedPaths))
            .put("modifiedPaths", JSONArray(modifiedPaths))
            .put("deletedPaths", JSONArray(deletedPaths))
            .put("totalAddedLines", totalAddedLines)
            .put("totalRemovedLines", totalRemovedLines)
            .put("truncatedFiles", truncatedFiles)
            .put("fileDiffs", diffsArr)
            .apply { if (!error.isNullOrBlank()) put("error", error) }
            .put("summary", summaryText)
    }
}

data class CheckpointRollbackResult(
    val ok: Boolean,
    val restoredWorkspace: VirtualWorkspace,
    val targetId: String,
    val targetLabel: String,
    val restoredFiles: List<String>,
    val removedFiles: List<String>,
    val error: String? = null,
) {
    val changed: Boolean get() = restoredFiles.isNotEmpty() || removedFiles.isNotEmpty()

    fun toJson(): JSONObject {
        val summaryText = when {
            !ok -> error ?: "Rollback gagal"
            !changed -> "Workspace sudah sama dengan '$targetLabel'"
            else -> "Rollback ke '$targetLabel': ${restoredFiles.size} dipulihkan, ${removedFiles.size} dihapus"
        }
        return JSONObject()
            .put("ok", ok)
            .put("checkpointId", targetId)
            .put("label", targetLabel)
            .put("changed", changed)
            .put("restoredFiles", JSONArray(restoredFiles))
            .put("removedFiles", JSONArray(removedFiles))
            .put("totalFiles", restoredWorkspace.files.size)
            .apply { if (!error.isNullOrBlank()) put("error", error) }
            .put("summary", summaryText)
    }
}

class WorkspaceCheckpointStore {
    private val lock = Any()
    private var baseline: WorkspaceSnapshot? = null
    private val checkpoints = mutableListOf<WorkspaceSnapshot>()
    private var seq = 0

    fun ensureBaseline(ws: VirtualWorkspace) {
        synchronized(lock) {
            if (baseline == null) {
                baseline = createSnapshotLocked(
                    id = BASELINE_ID,
                    label = "Run Baseline",
                    ws = ws,
                    autoCreated = true,
                )
            }
        }
    }

    fun saveCheckpoint(
        label: String,
        ws: VirtualWorkspace,
        autoCreated: Boolean = false,
    ): WorkspaceSnapshot {
        synchronized(lock) {
            if (baseline == null) {
                baseline = createSnapshotLocked(
                    id = BASELINE_ID,
                    label = "Run Baseline",
                    ws = ws,
                    autoCreated = true,
                )
            }
            seq += 1
            val cleanLabel = label.trim().ifBlank { "checkpoint-$seq" }.take(64)
            val snap = createSnapshotLocked(
                id = "cp-$seq",
                label = cleanLabel,
                ws = ws,
                autoCreated = autoCreated,
            )
            checkpoints.add(snap)
            while (checkpoints.size > MAX_CHECKPOINTS) {
                val evictIdx = checkpoints.indexOfFirst { it.autoCreated }.let { idx ->
                    if (idx >= 0) idx else 0
                }
                checkpoints.removeAt(evictIdx)
            }
            return snap
        }
    }

    fun hydrateFrom(persisted: List<PersistedWorkspaceCheckpoint>) {
        if (persisted.isEmpty()) return
        synchronized(lock) {
            if (checkpoints.isNotEmpty()) return
            var maxSeq = seq
            persisted.forEach { item ->
                if (item.id.equals(BASELINE_ID, ignoreCase = true)) {
                    if (baseline == null) {
                        baseline = WorkspaceSnapshot(
                            id = BASELINE_ID,
                            label = item.label.ifBlank { "Run Baseline" },
                            createdAt = item.createdAt,
                            autoCreated = item.autoCreated,
                            files = item.files.mapValues { (_, wf) -> wf.copy() },
                            activePath = item.activePath,
                            entryPath = item.entryPath,
                        )
                    }
                } else {
                    val numeric = Regex("""^cp-(\d+)$""").find(item.id)?.groupValues?.get(1)?.toIntOrNull()
                    if (numeric != null && numeric > maxSeq) maxSeq = numeric
                    checkpoints.add(
                        WorkspaceSnapshot(
                            id = item.id,
                            label = item.label,
                            createdAt = item.createdAt,
                            autoCreated = item.autoCreated,
                            files = item.files.mapValues { (_, wf) -> wf.copy() },
                            activePath = item.activePath,
                            entryPath = item.entryPath,
                        ),
                    )
                }
            }
            seq = maxSeq
            while (checkpoints.size > MAX_CHECKPOINTS) {
                val evictIdx = checkpoints.indexOfFirst { it.autoCreated }.let { idx -> if (idx >= 0) idx else 0 }
                checkpoints.removeAt(evictIdx)
            }
        }
    }

    fun toPersistedList(maxTotal: Int = MAX_PERSISTED_CHECKPOINTS): List<PersistedWorkspaceCheckpoint> {
        synchronized(lock) {
            if (checkpoints.isEmpty()) return emptyList()
            val latestGreen = checkpoints.lastOrNull { it.label.equals(VERIFIED_GREEN_LABEL, ignoreCase = true) }
            val chosen = LinkedHashMap<String, WorkspaceSnapshot>()
            checkpoints.takeLast(maxTotal).forEach { chosen[it.id] = it }
            if (latestGreen != null && !chosen.containsKey(latestGreen.id)) {
                val oldestNonGreenKey = chosen.entries.firstOrNull { !it.value.label.equals(VERIFIED_GREEN_LABEL, ignoreCase = true) }?.key
                if (oldestNonGreenKey != null) chosen.remove(oldestNonGreenKey)
                chosen[latestGreen.id] = latestGreen
            }
            return chosen.values
                .sortedBy { it.createdAt }
                .filter { snap ->
                    val totalBytes = snap.files.values.sumOf { it.content.length }
                    totalBytes <= MAX_PERSISTED_SNAPSHOT_CHARS
                }
                .map { snap ->
                    PersistedWorkspaceCheckpoint(
                        id = snap.id,
                        label = snap.label,
                        createdAt = snap.createdAt,
                        autoCreated = snap.autoCreated,
                        files = snap.files.mapValues { (_, wf) -> wf.copy() },
                        activePath = snap.activePath,
                        entryPath = snap.entryPath,
                    )
                }
        }
    }

    fun hasVerifiedGreenCheckpoint(): Boolean = synchronized(lock) {
        checkpoints.any { it.label.equals(VERIFIED_GREEN_LABEL, ignoreCase = true) }
    }

    fun listCheckpoints(): List<WorkspaceSnapshot> {
        synchronized(lock) {
            val out = mutableListOf<WorkspaceSnapshot>()
            baseline?.let { out.add(it) }
            out.addAll(checkpoints)
            return out
        }
    }

    fun diffAgainst(
        target: String = BASELINE_ID,
        currentWs: VirtualWorkspace,
        filterPath: String? = null,
    ): CheckpointDiffSummary {
        val snap = resolveSnapshot(target)
            ?: return CheckpointDiffSummary(
                ok = false,
                targetId = target,
                targetLabel = target,
                addedPaths = emptyList(),
                modifiedPaths = emptyList(),
                deletedPaths = emptyList(),
                totalAddedLines = 0,
                totalRemovedLines = 0,
                fileDiffs = emptyList(),
                error = "Checkpoint '$target' tidak ditemukan. Tersedia: ${availableTargetsSummary()}",
            )

        val cleanFilter = sanitizeFilterPath(filterPath)
            ?: if (!filterPath.isNullOrBlank()) {
                return CheckpointDiffSummary(
                    ok = false,
                    targetId = snap.id,
                    targetLabel = snap.label,
                    addedPaths = emptyList(),
                    modifiedPaths = emptyList(),
                    deletedPaths = emptyList(),
                    totalAddedLines = 0,
                    totalRemovedLines = 0,
                    fileDiffs = emptyList(),
                    error = "Filter path tidak valid: ${filterPath.take(80)}",
                )
            } else {
                null
            }

        fun matchesFilter(p: String): Boolean =
            cleanFilter == null || p == cleanFilter || p.startsWith("$cleanFilter/")

        val oldFiles = snap.files
        val newFiles = currentWs.files
        val allPaths = (oldFiles.keys + newFiles.keys)
            .filter(::matchesFilter)
            .distinct()
            .sorted()

        val addedPaths = mutableListOf<String>()
        val modifiedPaths = mutableListOf<String>()
        val deletedPaths = mutableListOf<String>()
        val fileDiffs = mutableListOf<UnifiedFileDiff>()
        var totalAdded = 0
        var totalRemoved = 0
        var truncatedFiles = 0

        val maxDiffFiles = if (cleanFilter != null) 25 else 18
        val maxLinesPerFile = if (cleanFilter != null && (newFiles.containsKey(cleanFilter) || oldFiles.containsKey(cleanFilter))) 140 else 70

        for (p in allPaths) {
            val oldText = oldFiles[p]?.content
            val newText = newFiles[p]?.content
            val status = when {
                oldText == null && newText != null -> {
                    addedPaths.add(p)
                    "added"
                }
                oldText != null && newText == null -> {
                    deletedPaths.add(p)
                    "deleted"
                }
                oldText != null && newText != null && oldText != newText -> {
                    modifiedPaths.add(p)
                    "modified"
                }
                else -> null
            } ?: continue

            val diff = WorkspaceGitEngine.generateUnifiedFileDiff(
                path = p,
                originalText = oldText.orEmpty(),
                modifiedText = newText.orEmpty(),
                status = status,
                maxDisplayLines = maxLinesPerFile,
            )
            totalAdded += diff.addedLines
            totalRemoved += diff.removedLines
            if (fileDiffs.size < maxDiffFiles) {
                fileDiffs.add(diff)
            } else {
                truncatedFiles += 1
            }
        }

        return CheckpointDiffSummary(
            ok = true,
            targetId = snap.id,
            targetLabel = snap.label,
            addedPaths = addedPaths,
            modifiedPaths = modifiedPaths,
            deletedPaths = deletedPaths,
            totalAddedLines = totalAdded,
            totalRemovedLines = totalRemoved,
            fileDiffs = fileDiffs,
            truncatedFiles = truncatedFiles,
        )
    }

    fun rollbackTo(
        target: String = "last_checkpoint",
        currentWs: VirtualWorkspace,
        pathsFilter: List<String>? = null,
    ): CheckpointRollbackResult {
        val snap = resolveSnapshot(target)
            ?: return CheckpointRollbackResult(
                ok = false,
                restoredWorkspace = currentWs,
                targetId = target,
                targetLabel = target,
                restoredFiles = emptyList(),
                removedFiles = emptyList(),
                error = "Checkpoint '$target' tidak ditemukan. Tersedia: ${availableTargetsSummary()}",
            )

        val normalizedFilters = if (!pathsFilter.isNullOrEmpty()) {
            val clean = mutableListOf<String>()
            for (raw in pathsFilter) {
                val p = sanitizeFilterPath(raw)
                    ?: return CheckpointRollbackResult(
                        ok = false,
                        restoredWorkspace = currentWs,
                        targetId = snap.id,
                        targetLabel = snap.label,
                        restoredFiles = emptyList(),
                        removedFiles = emptyList(),
                        error = "Path rollback tidak valid: ${raw.take(80)}",
                    )
                clean.add(p)
            }
            clean.distinct()
        } else {
            emptyList()
        }

        val nextFiles = LinkedHashMap<String, WorkspaceFile>()
        val restoredFiles = mutableListOf<String>()
        val removedFiles = mutableListOf<String>()

        if (normalizedFilters.isEmpty()) {
            snap.files.forEach { (p, wf) ->
                nextFiles[p] = wf.copy()
                if (currentWs.files[p]?.content != wf.content) {
                    restoredFiles.add(p)
                }
            }
            currentWs.files.keys.sorted().forEach { p ->
                if (!snap.files.containsKey(p)) {
                    removedFiles.add(p)
                }
            }
        } else {
            currentWs.files.forEach { (p, wf) -> nextFiles[p] = wf }
            val candidateKeys = (currentWs.files.keys + snap.files.keys)
                .filter { key -> normalizedFilters.any { f -> key == f || key.startsWith("$f/") } }
                .distinct()
                .sorted()
            for (k in candidateKeys) {
                val snapFile = snap.files[k]
                if (snapFile != null) {
                    if (currentWs.files[k]?.content != snapFile.content) {
                        restoredFiles.add(k)
                    }
                    nextFiles[k] = snapFile.copy()
                } else {
                    if (nextFiles.remove(k) != null) {
                        removedFiles.add(k)
                    }
                }
            }
        }

        val isVm = currentWs.vmBacked || currentWs.vmFileTree.isNotEmpty()
        val nextDeleted = if (isVm) {
            ((currentWs.deletedPaths.filterNot { it in nextFiles.keys }) + removedFiles).distinct()
        } else {
            currentWs.deletedPaths.filterNot { it in nextFiles.keys }
        }
        val nextVmTree = if (currentWs.vmFileTree.isNotEmpty()) {
            val removedSet = removedFiles.toSet()
            ((currentWs.vmFileTree.filterNot { it in removedSet }) + restoredFiles).distinct().sorted()
        } else {
            currentWs.vmFileTree
        }

        val nextEntry = WorkspaceEngine.pickEntryPath(nextFiles, snap.entryPath)
        val nextActive = when {
            nextFiles.containsKey(snap.activePath) -> snap.activePath
            nextFiles.containsKey(currentWs.activePath) -> currentWs.activePath
            else -> nextEntry
        }

        val restoredWs = currentWs.copy(
            files = nextFiles,
            activePath = nextActive,
            entryPath = nextEntry,
            lastBuildError = null,
            vmFileTree = nextVmTree,
            deletedPaths = nextDeleted,
            updatedAt = System.currentTimeMillis(),
        )

        return CheckpointRollbackResult(
            ok = true,
            restoredWorkspace = restoredWs,
            targetId = snap.id,
            targetLabel = snap.label,
            restoredFiles = restoredFiles.sorted(),
            removedFiles = removedFiles.sorted(),
        )
    }

    private fun resolveSnapshot(rawTarget: String): WorkspaceSnapshot? {
        synchronized(lock) {
            val t = rawTarget.trim()
            if (t.isEmpty() || t.equals(BASELINE_ID, ignoreCase = true)) {
                return baseline
            }
            if (t.equals("last_verified_green", ignoreCase = true) ||
                t.equals("last_green", ignoreCase = true) ||
                t.equals("verified-green", ignoreCase = true) ||
                t.equals("green", ignoreCase = true)
            ) {
                return checkpoints.lastOrNull { it.label.equals(VERIFIED_GREEN_LABEL, ignoreCase = true) }
                    ?: checkpoints.lastOrNull()
                    ?: baseline
            }
            if (t.equals("last_checkpoint", ignoreCase = true) ||
                t.equals("last", ignoreCase = true) ||
                t.equals("latest", ignoreCase = true)
            ) {
                return checkpoints.lastOrNull() ?: baseline
            }
            return checkpoints.lastOrNull { it.id.equals(t, ignoreCase = true) }
                ?: checkpoints.lastOrNull { it.label.equals(t, ignoreCase = true) }
                ?: if (baseline?.label.equals(t, ignoreCase = true)) baseline else null
        }
    }

    private fun availableTargetsSummary(): String {
        synchronized(lock) {
            val items = buildList {
                baseline?.let { add("${it.id} (${it.label})") }
                checkpoints.forEach { add("${it.id} (${it.label})") }
            }
            return if (items.isEmpty()) "kosong" else items.joinToString(", ")
        }
    }

    private fun createSnapshotLocked(
        id: String,
        label: String,
        ws: VirtualWorkspace,
        autoCreated: Boolean,
    ): WorkspaceSnapshot {
        val copied = LinkedHashMap<String, WorkspaceFile>(ws.files.size)
        ws.files.forEach { (k, v) -> copied[k] = v.copy() }
        return WorkspaceSnapshot(
            id = id,
            label = label,
            createdAt = System.currentTimeMillis(),
            autoCreated = autoCreated,
            files = copied,
            activePath = ws.activePath,
            entryPath = ws.entryPath,
        )
    }

    private fun sanitizeFilterPath(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val norm = WorkspaceEngine.normalizeWorkspacePath(raw).trimEnd('/')
        if (norm.isBlank()) return null
        val segments = norm.split('/')
        if (segments.any { it == ".." || it == "." || it.contains('\u0000') }) return null
        return norm
    }

    companion object {
        const val BASELINE_ID = "baseline"
        const val VERIFIED_GREEN_LABEL = "verified-green"
        private const val MAX_CHECKPOINTS = 16
        private const val MAX_PERSISTED_CHECKPOINTS = 5
        private const val MAX_PERSISTED_SNAPSHOT_CHARS = 1_500_000
    }
}
