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
    if (all.isNotEmpty()) _activeArtifact.value = all.last()
}

internal fun StudioViewModel.updateArtifactContentImpl(artifact: ArtifactItem, newContent: String) {
    val conv = activeConversation.value ?: return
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
    _activeArtifact.value = nextArtifact
    viewModelScope.launch {
        repository.saveConversation(
            conv.copy(
                messages = conv.messages.map { m ->
                    if (m.id == msgId) m.copy(content = updatedMarkdown) else m
                },
                updatedAt = System.currentTimeMillis(),
            )
        )
        showToast("Perubahan kode artifact disimpan")
    }
}

internal fun StudioViewModel.iterateArtifactWithAiImpl(artifact: ArtifactItem, instruction: String) {
    val clean = instruction.trim()
    if (clean.isEmpty()) return
    _activeArtifact.value = null
    val lang = artifact.language.ifBlank { "text" }
    val prompt = """Perbarui artifact `${artifact.title}` sesuai instruksi berikut:
$clean

Kode saat ini:
```$lang
${artifact.content.take(12_000)}
```"""
    sendMessage(overrideText = prompt)
}

internal fun StudioViewModel.sendArtifactToWorkspaceImpl(artifact: ArtifactItem) {
    val conv = activeConversation.value ?: return
    val ext = ArtifactEngine.getExtensionForLanguage(artifact.language)
    val targetPath = when (ext) {
        "html", "htm" -> "index.html"
        "tsx" -> if (conv.workspace?.files?.containsKey("src/App.tsx") == false) "src/App.tsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.tsx"
        "jsx" -> if (conv.workspace?.files?.containsKey("src/App.jsx") == false) "src/App.jsx" else "src/${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-")}.jsx"
        "css" -> "src/index.css"
        "js" -> "app.js"
        else -> "${artifact.title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "artifact" }}.$ext"
    }
    val nextWs = WorkspaceEngine.upsertWorkspaceFile(conv.workspace, targetPath, artifact.content)
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
        _activeArtifact.value = null
        _workspaceSheetOpen.value = true
        showToast("Dikirim ke Workspace: $targetPath")
    }
}

internal fun StudioViewModel.selectWorkspaceActiveFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    if (!ws.files.containsKey(path)) return
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = ws.copy(activePath = path)))
    }
}

internal fun StudioViewModel.updateWorkspaceFileContentImpl(path: String, content: String) {
    val conv = activeConversation.value ?: return
    val nextWs = WorkspaceEngine.upsertWorkspaceFile(conv.workspace, path, content)
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
    }
}

internal fun StudioViewModel.createWorkspaceFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val nextWs = WorkspaceEngine.upsertWorkspaceFile(conv.workspace, path, "")
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
    }
}

internal fun StudioViewModel.deleteWorkspaceFileImpl(path: String) {
    val conv = activeConversation.value ?: return
    val nextWs = WorkspaceEngine.removeWorkspaceFile(conv.workspace, path)
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
    }
}

internal fun StudioViewModel.renameWorkspaceFileImpl(oldPath: String, newRawPath: String) {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    val cleanNew = WorkspaceEngine.normalizeWorkspacePath(newRawPath)
    if (cleanNew.isBlank() || cleanNew == oldPath) return
    val oldFile = ws.files[oldPath] ?: return
    var nextWs = WorkspaceEngine.removeWorkspaceFile(ws, oldPath)
    nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, cleanNew, oldFile.content)
    if (ws.activePath == oldPath) {
        nextWs = nextWs.copy(activePath = cleanNew)
    }
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
        showToast("Dipindahkan ke $cleanNew")
    }
}

internal fun StudioViewModel.askAiAboutWorkspaceFileImpl(path: String) {
    val ws = activeConversation.value?.workspace ?: return
    val file = ws.files[path] ?: return
    val preview = file.content.lineSequence().take(45).joinToString("\n")
    _composerDraft.value = "Tolong tinjau dan tingkatkan file `$path` (${file.language}, ${file.content.lines().size} baris) pada workspace:\n```${file.language}\n$preview\n```"
    _workspaceSheetOpen.value = false
}

internal fun StudioViewModel.scaffoldWorkspaceConfigsImpl() {
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty()) {
        showToast("Buat minimal satu file aplikasi terlebih dahulu")
        return
    }
    val entries = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
    var nextWs = ws
    var addedCount = 0
    for ((path, content) in entries) {
        if (!ws.files.containsKey(path)) {
            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, path, content)
            addedCount++
        }
    }
    if (addedCount == 0) {
        showToast("Konfigurasi runnable (Vite/TS/Tailwind) sudah lengkap")
        return
    }
    viewModelScope.launch {
        repository.saveConversation(conv.copy(workspace = nextWs, updatedAt = System.currentTimeMillis()))
        showToast("$addedCount file konfigurasi proyek ditambahkan")
    }
}

internal fun StudioViewModel.buildWorkspaceZipBytesImpl(): ByteArray? {
    val ws = activeConversation.value?.workspace ?: return null
    if (ws.files.isEmpty()) return null
    return WorkspaceEngine.buildProjectZipBytes(ws.files, ws.plan?.title)
}

internal fun StudioViewModel.saveImageAttachmentToWorkspaceAssetsImpl(attachment: Attachment) {
    val conv = activeConversation.value ?: run {
        showToast("Buka sesi percakapan terlebih dahulu")
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        val rawB64 = attachment.data?.takeIf { it.isNotBlank() }
            ?: StudioRepository.readAttachmentBase64(attachment)
        if (rawB64.isNullOrBlank()) {
            showToast("Data gambar tidak ditemukan")
            return@launch
        }
        val cleanName = attachment.name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_')
            .ifBlank { "asset_${System.currentTimeMillis()}.png" }
        val ext = cleanName.substringAfterLast('.', "").lowercase()
        val safeExt = when {
            ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> ext
            attachment.mimeType.contains("webp", ignoreCase = true) -> "webp"
            attachment.mimeType.contains("jpeg", ignoreCase = true) || attachment.mimeType.contains("jpg", ignoreCase = true) -> "jpg"
            else -> "png"
        }
        val fileName = if (cleanName.contains('.')) cleanName else "$cleanName.$safeExt"
        val targetPath = WorkspaceEngine.normalizeWorkspacePath("public/assets/$fileName")
        val safeMime = attachment.mimeType.takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/$safeExt"
        val dataUri = "data:$safeMime;base64,${rawB64.replace(Regex("\\s+"), "")}"

        val baseConv = activeConversation.value ?: conv
        var nextWs = WorkspaceEngine.upsertWorkspaceFile(
            baseConv.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
            targetPath,
            dataUri,
        )
        nextWs = nextWs.copy(activePath = targetPath)
        repository.saveConversation(
            baseConv.copy(
                builderMode = BuilderMode.EMERGENT,
                workspace = nextWs,
                updatedAt = System.currentTimeMillis(),
            )
        )
        showToast("Disimpan ke $targetPath")
    }
}
