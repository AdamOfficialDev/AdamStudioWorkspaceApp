package com.adamstudio.workspace.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal fun StudioViewModel.openLatestArtifactImpl() {
    val conv = activeConversation.value ?: return
    val all = conv.messages.filter { it.role == "assistant" }
        .flatMap { ArtifactEngine.extractArtifactsFromMarkdown(it.id, it.content) }
    if (all.isNotEmpty()) setActiveArtifactFor(conv.id, all.last())
}

internal fun StudioViewModel.updateArtifactContentImpl(
    artifact: ArtifactItem,
    newContent: String,
    targetConversationId: String? = activeConversationId.value,
) {
    val targetId = targetConversationId ?: activeConversationId.value ?: return
    val conv = conversations.value.find { it.id == targetId } ?: return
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
        showToast("Bundle HTML gabung tidak dapat disave langsung ke satu blok; edit blok HTML/CSS/JS individual atau kirim ke Workspace")
        return
    }
    val nextArtifact = artifact.copy(content = newContent)
    setActiveArtifactFor(targetId, nextArtifact)
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            latest.copy(
                messages = latest.messages.map { m ->
                    if (m.id == msgId) m.copy(content = updatedMarkdown) else m
                },
                updatedAt = System.currentTimeMillis(),
            )
        }
        showToast("Perubahan kode artifact disimpan")
    }
}

internal fun StudioViewModel.iterateArtifactWithAiImpl(
    artifact: ArtifactItem,
    instruction: String,
    targetConversationId: String? = activeConversationId.value,
) {
    val clean = instruction.trim()
    if (clean.isEmpty()) return
    val targetKey = targetConversationId ?: currentSessionKey()
    setActiveArtifactFor(targetKey, null)
    val lang = artifact.language.ifBlank { "text" }
    val prompt = """Perbarui artifact `${artifact.title}` sesuai instruksi berikut:
$clean

Kode saat ini:
```$lang
${artifact.content.take(12_000)}
```"""
    sendMessageImpl(overrideText = prompt, targetConversationId = targetConversationId)
}

internal fun StudioViewModel.sendArtifactToWorkspaceImpl(
    artifact: ArtifactItem,
    targetConversationId: String? = activeConversationId.value,
) {
    val targetId = targetConversationId ?: activeConversationId.value ?: return
    val conv = conversations.value.find { it.id == targetId } ?: return
    val ext = ArtifactEngine.getExtensionForLanguage(artifact.language)
    val targetPath = when (ext) {
        "html", "htm" -> "index.html"
        "tsx" -> if (conv.workspace?.files?.containsKey("src/App.tsx") == false) "src/App.tsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.tsx"
        "jsx" -> if (conv.workspace?.files?.containsKey("src/App.jsx") == false) "src/App.jsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.jsx"
        "css" -> "src/index.css"
        "js" -> "app.js"
        else -> "${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "artifact" }}.$ext"
    }
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            val nextWs = WorkspaceEngine.upsertWorkspaceFile(latest.workspace, targetPath, artifact.content)
            latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
        }
        setActiveArtifactFor(targetId, null)
        setWorkspaceSheetOpenFor(targetId, true)
        showToast("Dikirim ke Workspace: $targetPath")
        if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
            scheduleDebouncedVmSyncImpl(targetId, delayMs = 600L)
        }
    }
}

internal fun StudioViewModel.selectWorkspaceActiveFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    if (!ws.files.containsKey(path)) return
    val targetId = conv.id
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            if (!latestWs.files.containsKey(path)) return@updateConversationById latest
            latest.copy(workspace = latestWs.copy(activePath = path))
        }
    }
}

internal fun StudioViewModel.updateWorkspaceFileContentImpl(path: String, content: String) {
    val conv = activeConversation.value ?: return
    val targetId = conv.id
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            val nextWs = WorkspaceEngine.upsertWorkspaceFile(latest.workspace, path, content)
            latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
        }
        if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
            scheduleDebouncedVmSyncImpl(targetId, delayMs = 1500L)
        }
    }
}

internal fun StudioViewModel.createWorkspaceFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val targetId = conv.id
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            val nextWs = WorkspaceEngine.upsertWorkspaceFile(latest.workspace, path, "")
            latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
        }
        if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
            scheduleDebouncedVmSyncImpl(targetId, delayMs = 800L)
        }
    }
}

internal fun StudioViewModel.deleteWorkspaceFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val targetId = conv.id
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            val nextWs = WorkspaceEngine.removeWorkspaceFile(latest.workspace, path)
            latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
        }
        if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
            scheduleDebouncedVmSyncImpl(targetId, delayMs = 800L)
        }
    }
}

internal fun StudioViewModel.renameWorkspaceFileImpl(oldPath: String, newRawPath: String) {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    val cleanNew = WorkspaceEngine.normalizeWorkspacePath(newRawPath)
    if (cleanNew.isBlank() || cleanNew == oldPath) return
    if (!ws.files.containsKey(oldPath)) return
    val targetId = conv.id
    viewModelScope.launch {
        updateConversationById(targetId, fallback = conv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            val oldFile = latestWs.files[oldPath] ?: return@updateConversationById latest
            var nextWs = WorkspaceEngine.removeWorkspaceFile(latestWs, oldPath)
            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, cleanNew, oldFile.content)
            if (latestWs.activePath == oldPath) {
                nextWs = nextWs.copy(activePath = cleanNew)
            }
            latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
        }
        showToast("Dipindahkan ke $cleanNew")
        if (ws.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
            scheduleDebouncedVmSyncImpl(targetId, delayMs = 800L)
        }
    }
}

internal fun StudioViewModel.askAiAboutWorkspaceFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    val file = ws.files[path] ?: return
    val originKey = conv.id
    val preview = file.content.lineSequence().take(45).joinToString("\n")
    mutateComposerStateFor(originKey) { cur ->
        cur.copy(
            draft = "Tolong tinjau dan tingkatkan file `$path` (${file.language}, ${file.content.lines().size} baris) pada workspace:\n```${file.language}\n$preview\n```"
        )
    }
    setWorkspaceSheetOpenFor(originKey, false)
}

internal fun StudioViewModel.scaffoldWorkspaceConfigsImpl() {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty()) {
        showToast("Buat minimal satu file aplikasi terlebih dahulu")
        return
    }
    val targetId = conv.id
    viewModelScope.launch {
        var addedCount = 0
        updateConversationById(targetId, fallback = conv) { latest ->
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
            showToast("Konfigurasi runnable (Vite/TS/Tailwind) sudah lengkap")
        } else {
            showToast("$addedCount file konfigurasi proyek ditambahkan")
            if (ws.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSyncImpl(targetId, delayMs = 600L)
            }
        }
    }
}

internal fun StudioViewModel.buildWorkspaceZipBytesImpl(): ByteArray? {
    val ws = activeConversation.value?.workspace ?: return null
    if (ws.files.isEmpty()) return null
    return WorkspaceEngine.buildProjectZipBytes(ws.files, ws.plan?.title)
}

internal fun StudioViewModel.saveImageAttachmentToWorkspaceAssetsImpl(
    attachment: Attachment,
    targetConversationId: String? = activeConversationId.value,
) {
    val targetId = targetConversationId ?: activeConversationId.value
    val conv = targetId?.let { id -> conversations.value.find { it.id == id } } ?: run {
        showToast("Buka sesi percakapan terlebih dahulu")
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        val rawB64 = attachment.data?.takeIf { it.isNotBlank() }
            ?: StudioRepository.readAttachmentBase64(attachment)
        if (rawB64.isNullOrBlank()) {
            showToast("Data media tidak ditemukan")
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

        updateConversationById(conv.id, fallback = conv) { latest ->
            var nextWs = WorkspaceEngine.upsertWorkspaceFile(
                latest.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                targetPath,
                dataUri,
            )
            nextWs = nextWs.copy(activePath = targetPath)
            latest.copy(
                builderMode = if (latest.builderMode == BuilderMode.REANIMATE) BuilderMode.REANIMATE else BuilderMode.EMERGENT,
                workspace = nextWs,
                updatedAt = System.currentTimeMillis(),
            )
        }
        showToast("Disimpan ke $targetPath")
    }
}
