package com.adamstudio.workspace.domain

import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.github.difflib.DiffUtils
import com.github.difflib.UnifiedDiffUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

data class UnifiedFileDiff(
    val path: String,
    val status: String,
    val addedLines: Int,
    val removedLines: Int,
    val diffLines: List<String>,
)

data class LocalGitCommitInfo(
    val commitId: String,
    val shortId: String,
    val message: String,
    val author: String,
    val timestampMs: Long,
)

object WorkspaceGitEngine {

    fun generateUnifiedFileDiff(
        path: String,
        originalText: String,
        modifiedText: String,
        status: String = "modified",
        maxDisplayLines: Int = 180,
    ): UnifiedFileDiff {
        val originalLines = if (originalText.isEmpty()) emptyList() else originalText.replace("\r\n", "\n").split('\n')
        val revisedLines = if (modifiedText.isEmpty()) emptyList() else modifiedText.replace("\r\n", "\n").split('\n')

        val patch = DiffUtils.diff(originalLines, revisedLines)
        val unified = UnifiedDiffUtils.generateUnifiedDiff(
            "a/$path",
            "b/$path",
            originalLines,
            patch,
            3,
        )

        var added = 0
        var removed = 0
        val bodyLines = mutableListOf<String>()
        unified.forEachIndexed { idx, line ->
            // Skip the redundant file header lines (--- a/... and +++ b/...) since UI displays the path
            if (idx < 2 && (line.startsWith("--- ") || line.startsWith("+++ "))) return@forEachIndexed
            if (line.startsWith("+") && !line.startsWith("+++")) added++
            if (line.startsWith("-") && !line.startsWith("---")) removed++
            if (bodyLines.size < maxDisplayLines) {
                bodyLines.add(line)
            }
        }
        if (unified.size - 2 > maxDisplayLines) {
            bodyLines.add("… (${(unified.size - 2) - maxDisplayLines} baris diff lainnya dipotong)")
        }

        return UnifiedFileDiff(
            path = path,
            status = status,
            addedLines = added,
            removedLines = removed,
            diffLines = bodyLines,
        )
    }

    private val repoLocks = ConcurrentHashMap<String, Mutex>()

    private fun lockKey(filesDir: File, conversationId: String): String {
        val safeId = conversationId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }
        return "${filesDir.absolutePath}::$safeId"
    }

    private suspend fun <T> withRepoLock(
        filesDir: File,
        conversationId: String,
        block: () -> T,
    ): T {
        val mutex = repoLocks.computeIfAbsent(lockKey(filesDir, conversationId)) { Mutex() }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                block()
            }
        }
    }

    private fun repoDirFor(filesDir: File, conversationId: String): File {
        val safeId = conversationId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }
        return File(File(filesDir, "workspace_git"), safeId)
    }

    private fun openOrInitGit(repoDir: File): Git {
        val dotGit = File(repoDir, ".git")
        return if (dotGit.exists()) {
            Git.open(repoDir)
        } else {
            repoDir.mkdirs()
            Git.init().setDirectory(repoDir).setInitialBranch("main").call()
        }
    }

    private fun syncWorkspaceFilesToWorkingTree(repoDir: File, files: Map<String, WorkspaceFile>) {
        val canonicalRepo = repoDir.canonicalFile
        val safeFiles = LinkedHashMap<String, WorkspaceFile>(files.size)
        for ((rawPath, vFile) in files) {
            val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
            if (norm.isBlank()) continue
            val candidate = File(canonicalRepo, norm)
            if (!StudioRepository.isFileInsideDirectory(candidate, canonicalRepo)) continue
            safeFiles[norm] = vFile
        }

        // Delete tracked working-tree files outside .git that are no longer in workspace
        fun cleanDir(dir: File, relPrefix: String) {
            dir.listFiles()?.forEach { child ->
                if (child.name == ".git") return@forEach
                val relPath = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                if (child.isDirectory) {
                    cleanDir(child, relPath)
                    if (child.listFiles()?.isEmpty() == true) {
                        child.delete()
                    }
                } else if (!safeFiles.containsKey(relPath)) {
                    child.delete()
                }
            }
        }
        cleanDir(canonicalRepo, "")

        safeFiles.forEach { (path, vFile) ->
            val target = File(canonicalRepo, path)
            val parent = target.parentFile
            if (parent != null && parent.canonicalFile != canonicalRepo && !StudioRepository.isFileInsideDirectory(parent, canonicalRepo)) {
                return@forEach
            }
            parent?.mkdirs()
            if (StudioRepository.isFileInsideDirectory(target, canonicalRepo)) {
                target.writeText(vFile.content, StandardCharsets.UTF_8)
            }
        }
    }

    suspend fun commitWorkspaceSnapshot(
        filesDir: File,
        conversationId: String,
        files: Map<String, WorkspaceFile>,
        commitMessage: String,
    ): Result<LocalGitCommitInfo> = withRepoLock(filesDir, conversationId) {
        runCatching {
            val dir = repoDirFor(filesDir, conversationId)
            openOrInitGit(dir).use { git ->
                syncWorkspaceFilesToWorkingTree(dir, files)
                git.add().addFilepattern(".").call()
                git.add().setUpdate(true).addFilepattern(".").call()

                val status = git.status().call()
                if (status.isClean && hasAtLeastOneCommit(git)) {
                    error("Tidak ada perubahan baru dibanding snapshot Git terakhir.")
                }

                val author = PersonIdent("Adam Studio", "studio@adam.local")
                val commit = git.commit()
                    .setAuthor(author)
                    .setCommitter(author)
                    .setMessage(commitMessage.ifBlank { "chore(snapshot): simpan perubahan workspace" })
                    .setAllowEmpty(false)
                    .call()

                commit.toInfo()
            }
        }
    }

    suspend fun getCommitHistory(
        filesDir: File,
        conversationId: String,
        limit: Int = 25,
    ): List<LocalGitCommitInfo> = withRepoLock(filesDir, conversationId) {
        runCatching {
            val dir = repoDirFor(filesDir, conversationId)
            if (!File(dir, ".git").exists()) return@runCatching emptyList()
            Git.open(dir).use { git ->
                if (!hasAtLeastOneCommit(git)) return@runCatching emptyList()
                git.log().setMaxCount(limit).call().map { it.toInfo() }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun getCommitUnifiedDiffs(
        filesDir: File,
        conversationId: String,
        commitId: String,
    ): List<UnifiedFileDiff> = withRepoLock(filesDir, conversationId) {
        runCatching {
            val dir = repoDirFor(filesDir, conversationId)
            if (!File(dir, ".git").exists()) return@runCatching emptyList()
            Git.open(dir).use { git ->
                val repo = git.repository
                RevWalk(repo).use { revWalk ->
                    val targetCommit = revWalk.parseCommit(ObjectId.fromString(commitId))
                    val reader = repo.newObjectReader()
                    val newTreeIter = CanonicalTreeParser().apply {
                        reset(reader, targetCommit.tree.id)
                    }
                    val oldTreeIter = if (targetCommit.parentCount > 0) {
                        val parent = revWalk.parseCommit(targetCommit.getParent(0).id)
                        CanonicalTreeParser().apply {
                            reset(reader, parent.tree.id)
                        }
                    } else {
                        EmptyTreeIterator()
                    }

                    val out = ByteArrayOutputStream()
                    DiffFormatter(out).use { formatter ->
                        formatter.setRepository(repo)
                        formatter.setDetectRenames(true)
                        val entries = formatter.scan(oldTreeIter, newTreeIter)
                        entries.take(25).map { entry ->
                            out.reset()
                            formatter.format(entry)
                            val rawPatch = out.toString(StandardCharsets.UTF_8.name())
                            val path = if (entry.changeType == DiffEntry.ChangeType.DELETE) entry.oldPath else entry.newPath
                            val lines = rawPatch.lines()
                                .filterNot { it.startsWith("diff --git ") || it.startsWith("index ") || it.startsWith("--- ") || it.startsWith("+++ ") || it.startsWith("new file mode") || it.startsWith("deleted file mode") }
                                .take(160)
                            val added = lines.count { it.startsWith("+") }
                            val removed = lines.count { it.startsWith("-") }
                            val statusStr = when (entry.changeType) {
                                DiffEntry.ChangeType.ADD -> "added"
                                DiffEntry.ChangeType.DELETE -> "deleted"
                                DiffEntry.ChangeType.RENAME -> "renamed"
                                else -> "modified"
                            }
                            UnifiedFileDiff(
                                path = path,
                                status = statusStr,
                                addedLines = added,
                                removedLines = removed,
                                diffLines = lines,
                            )
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun loadFilesAtCommit(
        filesDir: File,
        conversationId: String,
        commitId: String,
    ): Result<Map<String, String>> = withRepoLock(filesDir, conversationId) {
        runCatching {
            val dir = repoDirFor(filesDir, conversationId)
            if (!File(dir, ".git").exists()) error("Repository Git lokal belum ada.")
            Git.open(dir).use { git ->
                val repo = git.repository
                RevWalk(repo).use { revWalk ->
                    val commit = revWalk.parseCommit(ObjectId.fromString(commitId))
                    val restored = LinkedHashMap<String, String>()
                    TreeWalk(repo).use { walk ->
                        walk.addTree(commit.tree)
                        walk.isRecursive = true
                        while (walk.next()) {
                            val path = walk.pathString
                            val objId = walk.getObjectId(0)
                            val loader = repo.open(objId)
                            if (loader.size <= 512_000L) {
                                restored[path] = String(loader.bytes, StandardCharsets.UTF_8)
                            }
                        }
                    }
                    restored
                }
            }
        }
    }

    private fun hasAtLeastOneCommit(git: Git): Boolean {
        return runCatching { git.repository.resolve("HEAD") != null }.getOrDefault(false)
    }

    private fun RevCommit.toInfo(): LocalGitCommitInfo {
        return LocalGitCommitInfo(
            commitId = name,
            shortId = name.take(7),
            message = shortMessage,
            author = authorIdent?.name ?: "Adam Studio",
            timestampMs = commitTime.toLong() * 1000L,
        )
    }
}
