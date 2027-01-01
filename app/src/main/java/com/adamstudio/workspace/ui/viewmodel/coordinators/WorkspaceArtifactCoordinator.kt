package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Coordinates Markdown artifacts (live canvas preview, inline code editing, AI iteration)
 * and local IDE workspace file operations before delegating VM sync scheduling to Daytona.
 */
internal class WorkspaceArtifactCoordinator(
    private val host: StudioCoordinatorHost,
    private val sendMessage: (overrideText: String?, targetConversationId: String?) -> Unit,
    private val scheduleDebouncedVmSync: (targetConvId: String, delayMs: Long) -> Unit,
) {

    fun openLatestArtifact() {
        val conv = host.activeConversation.value ?: return
        val all = conv.messages.filter { it.role == "assistant" }
            .flatMap { ArtifactEngine.extractArtifactsFromMarkdown(it.id, it.content) }
        if (all.isNotEmpty()) host.setActiveArtifactFor(conv.id, all.last())
    }

    fun updateArtifactContent(
        artifact: ArtifactItem,
        newContent: String,
        targetConversationId: String? = host.activeConversationId.value,
    ) {
        val targetId = targetConversationId ?: host.activeConversationId.value ?: return
        val conv = host.conversations.value.find { it.id == targetId } ?: return
        val msgId = artifact.id.substringBefore("-artifact-", "")
        if (msgId.isBlank()) return
        val targetMsg = conv.messages.find { it.id == msgId } ?: return
        val oldTrimmed = artifact.content.trimEnd()
        val regex = Regex("""```([\w-]*)\n([\s\S]*?)```""")
        var updatedMarkdown = targetMsg.content
        var replaced = false
        for (match in regex.findAll(targetMsg.content)) {
            val body = match.groupValues[2].removeSuffix("\n")
            if (body == artifact.content || body.trimEnd() == oldTrimmed) {
                val langTag = match.groupValues[1]
                val replacement = "```$langTag\n$newContent\n```"
                updatedMarkdown = targetMsg.content.replaceRange(match.range, replacement)
                replaced = true
                break
            }
        }
        if (!replaced) {
            host.showToast("Bundle HTML gabung tidak dapat disave langsung ke satu blok; edit blok HTML/CSS/JS individual atau kirim ke Workspace")
            return
        }
        val nextArtifact = artifact.copy(content = newContent)
        host.setActiveArtifactFor(targetId, nextArtifact)
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                latest.copy(
                    messages = latest.messages.map { m ->
                        if (m.id == msgId) m.copy(content = updatedMarkdown) else m
                    },
                    updatedAt = System.currentTimeMillis(),
                )
            }
            host.showToast("Perubahan kode artifact disimpan")
        }
    }

    fun iterateArtifactWithAi(
        artifact: ArtifactItem,
        instruction: String,
        targetConversationId: String? = host.activeConversationId.value,
    ) {
        val clean = instruction.trim()
        if (clean.isEmpty()) return
        val targetKey = targetConversationId ?: host.currentSessionKey()
        host.setActiveArtifactFor(targetKey, null)
        val lang = artifact.language.ifBlank { "text" }
        val prompt = """Perbarui artifact `${artifact.title}` sesuai instruksi berikut:
$clean

Kode saat ini:
```$lang
${artifact.content.take(12_000)}
```"""
        sendMessage(prompt, targetConversationId)
    }

    fun sendArtifactToWorkspace(
        artifact: ArtifactItem,
        targetConversationId: String? = host.activeConversationId.value,
    ) {
        val targetId = targetConversationId ?: host.activeConversationId.value ?: return
        val conv = host.conversations.value.find { it.id == targetId } ?: return
        val ext = ArtifactEngine.getExtensionForLanguage(artifact.language)
        val targetPath = when (ext) {
            "html", "htm" -> "index.html"
            "tsx" -> if (conv.workspace?.files?.containsKey("src/App.tsx") == false) "src/App.tsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.tsx"
            "jsx" -> if (conv.workspace?.files?.containsKey("src/App.jsx") == false) "src/App.jsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.jsx"
            "css" -> "src/index.css"
            "js" -> "app.js"
            else -> "${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "artifact" }}.$ext"
        }
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val nextWs = WorkspaceEngine.upsertWorkspaceFile(latest.workspace, targetPath, artifact.content)
                latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
            }
            host.setActiveArtifactFor(targetId, null)
            host.setWorkspaceSheetOpenFor(targetId, true)
            host.showToast("Dikirim ke Workspace: $targetPath")
            if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSync(targetId, 600L)
            }
        }
    }

    fun selectWorkspaceActiveFile(path: String) {
        val conv = host.activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (!ws.files.containsKey(path)) return
        val targetId = conv.id
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val latestWs = latest.workspace ?: return@updateConversationById latest
                if (!latestWs.files.containsKey(path)) return@updateConversationById latest
                latest.copy(workspace = latestWs.copy(activePath = path))
            }
        }
    }

    fun updateWorkspaceFileContent(path: String, content: String) {
        val conv = host.activeConversation.value ?: return
        val targetId = conv.id
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val nextWs = WorkspaceEngine.upsertWorkspaceFile(latest.workspace, path, content)
                latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
            }
            if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSync(targetId, 1500L)
            }
        }
    }

    fun createWorkspaceFile(path: String) {
        val conv = host.activeConversation.value ?: return
        val targetId = conv.id
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val nextWs = WorkspaceEngine.upsertWorkspaceFile(latest.workspace, path, "")
                latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
            }
            if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSync(targetId, 800L)
            }
        }
    }

    fun deleteWorkspaceFile(path: String) {
        val conv = host.activeConversation.value ?: return
        val targetId = conv.id
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val nextWs = WorkspaceEngine.removeWorkspaceFile(latest.workspace, path)
                latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
            }
            if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSync(targetId, 800L)
            }
        }
    }

    fun renameWorkspaceFile(oldPath: String, newRawPath: String) {
        val conv = host.activeConversation.value ?: return
        val ws = conv.workspace ?: return
        val cleanNew = WorkspaceEngine.normalizeWorkspacePath(newRawPath)
        if (cleanNew.isBlank() || cleanNew == oldPath) return
        if (!ws.files.containsKey(oldPath)) return
        val targetId = conv.id
        host.scope.launch {
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val latestWs = latest.workspace ?: return@updateConversationById latest
                val oldFile = latestWs.files[oldPath] ?: return@updateConversationById latest
                var nextWs = WorkspaceEngine.removeWorkspaceFile(latestWs, oldPath)
                nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, cleanNew, oldFile.content)
                if (latestWs.activePath == oldPath) {
                    nextWs = nextWs.copy(activePath = cleanNew)
                }
                latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
            }
            host.showToast("Dipindahkan ke $cleanNew")
            if (ws.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSync(targetId, 800L)
            }
        }
    }

    fun askAiAboutWorkspaceFile(path: String) {
        val conv = host.activeConversation.value ?: return
        val ws = conv.workspace ?: return
        val file = ws.files[path] ?: return
        val originKey = conv.id
        val preview = file.content.lineSequence().take(45).joinToString("\n")
        host.mutateComposerStateFor(originKey) { cur ->
            cur.copy(
                draft = "Tolong tinjau dan tingkatkan file `$path` (${file.language}, ${file.content.lines().size} baris) pada workspace:\n```${file.language}\n$preview\n```"
            )
        }
        host.setWorkspaceSheetOpenFor(originKey, false)
    }

    fun scaffoldWorkspaceConfigs() {
        val conv = host.activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty()) {
            host.showToast("Buat minimal satu file aplikasi terlebih dahulu")
            return
        }
        val targetId = conv.id
        host.scope.launch {
            var addedCount = 0
            host.updateConversationById(targetId, fallback = conv) { latest ->
                val latestWs = latest.workspace ?: return@updateConversationById latest
                val entries = WorkspaceEngine.scaffoldRunnableProjectFiles(latestWs.files, latestWs.plan?.title)
                var nextWs = latestWs
                for ((path, content) in entries) {
                    if (!latestWs.files.containsKey(path)) {
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, path, content)
                        addedCount++
                    }
                }
                if (addedCount > 0) {
                    latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
                } else {
                    latest
                }
            }
            if (addedCount == 0) {
                host.showToast("Konfigurasi runnable (Vite/TS/Tailwind) sudah lengkap")
            } else {
                host.showToast("$addedCount file konfigurasi proyek ditambahkan")
                if (ws.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                    scheduleDebouncedVmSync(targetId, 600L)
                }
            }
        }
    }

    fun buildWorkspaceZipBytes(): ByteArray? {
        val ws = host.activeConversation.value?.workspace ?: return null
        if (ws.files.isEmpty()) return null
        return WorkspaceEngine.buildProjectZipBytes(ws.files, ws.plan?.title)
    }

    fun saveImageAttachmentToWorkspaceAssets(
        attachment: Attachment,
        targetConversationId: String? = host.activeConversationId.value,
    ) {
        val targetId = targetConversationId ?: host.activeConversationId.value
        val conv = targetId?.let { id -> host.conversations.value.find { it.id == id } } ?: run {
            host.showToast("Buka sesi percakapan terlebih dahulu")
            return
        }
        host.scope.launch(Dispatchers.IO) {
            val rawB64 = attachment.data?.takeIf { it.isNotBlank() }
                ?: StudioRepository.readAttachmentBase64(attachment)
            if (rawB64.isNullOrBlank()) {
                com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.ARTIFACT,
                    event = "artifact_media_missing",
                    message = "Data media '${attachment.name}' tidak ditemukan saat disimpan ke workspace.",
                )
                host.showToast("Data media tidak ditemukan")
                return@launch
            }
            val isAudio = attachment.kind.equals("audio", ignoreCase = true) ||
                attachment.mimeType.startsWith("audio/", ignoreCase = true) ||
                attachment.name.substringAfterLast('.', "").lowercase() in setOf("wav", "mp3", "ogg", "m4a", "aac", "flac")
            val defaultExt = if (isAudio) "wav" else "png"
            val cleanName = attachment.name
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('_')
                .ifBlank { "asset_${System.currentTimeMillis()}.$defaultExt" }
            val ext = cleanName.substringAfterLast('.', "").lowercase()
            val safeExt = if (isAudio) {
                when {
                    ext in setOf("wav", "mp3", "ogg", "m4a", "aac", "flac", "webm") -> ext
                    attachment.mimeType.contains("mpeg", ignoreCase = true) || attachment.mimeType.contains("mp3", ignoreCase = true) -> "mp3"
                    attachment.mimeType.contains("ogg", ignoreCase = true) -> "ogg"
                    attachment.mimeType.contains("mp4", ignoreCase = true) || attachment.mimeType.contains("m4a", ignoreCase = true) -> "m4a"
                    else -> "wav"
                }
            } else {
                when {
                    ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> ext
                    attachment.mimeType.contains("webp", ignoreCase = true) -> "webp"
                    attachment.mimeType.contains("jpeg", ignoreCase = true) || attachment.mimeType.contains("jpg", ignoreCase = true) -> "jpg"
                    else -> "png"
                }
            }
            val fileName = if (cleanName.contains('.')) cleanName else "$cleanName.$safeExt"
            val folder = if (isAudio) "public/audio" else "public/assets"
            val targetPath = WorkspaceEngine.normalizeWorkspacePath("$folder/$fileName")
            val safeMime = if (isAudio) {
                attachment.mimeType.takeIf { it.startsWith("audio/", ignoreCase = true) } ?: "audio/$safeExt"
            } else {
                attachment.mimeType.takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/$safeExt"
            }
            val dataUri = "data:$safeMime;base64,${rawB64.replace(Regex("\\s+"), "")}"

            host.updateConversationById(conv.id, fallback = conv) { latest ->
                var nextWs = WorkspaceEngine.upsertWorkspaceFile(
                    latest.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                    targetPath,
                    dataUri,
                )
                nextWs = nextWs.copy(activePath = targetPath)
                latest.copy(
                    builderMode = if (latest.builderMode.usesEmergentHarness) latest.builderMode else BuilderMode.EMERGENT,
                    workspace = nextWs,
                    updatedAt = System.currentTimeMillis(),
                )
            }
            host.showToast("Disimpan ke $targetPath")
        }
    }
}
