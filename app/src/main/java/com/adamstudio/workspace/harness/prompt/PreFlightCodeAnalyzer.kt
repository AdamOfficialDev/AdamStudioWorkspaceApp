package com.adamstudio.workspace.harness.prompt

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.HarnessRuntime
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun collectTextAttachmentsMap(messages: List<ChatMessage>): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    for (m in messages) {
        m.attachments.orEmpty().forEach { att ->
            if (att.kind == "text" && !att.textContent.isNullOrBlank()) {
                val rawName = att.name.trim()
                if (rawName.isNotEmpty()) {
                    map[rawName] = att.textContent
                    val norm = WorkspaceEngine.normalizeWorkspacePath(rawName)
                    if (norm.isNotEmpty()) map[norm] = att.textContent
                }
            }
        }
    }
    return map
}

internal fun collectMediaAttachments(messages: List<ChatMessage>): List<Attachment> {
    val byId = LinkedHashMap<String, Attachment>()
    for (m in messages) {
        if (!m.role.equals("user", ignoreCase = true)) continue
        m.attachments.orEmpty().forEach { att ->
            val isVideo = att.kind.equals("video", ignoreCase = true) ||
                att.mimeType.startsWith("video/", ignoreCase = true)
            if (isVideo && att.id.isNotBlank()) {
                byId[att.id] = att
            }
        }
    }
    return byId.values.toList()
}

internal fun buildRawVideoAttachmentsHint(videoAttachments: List<Attachment>): String {
    if (videoAttachments.isEmpty()) return ""
    return buildString {
        appendLine("[LAMPIRAN VIDEO MENTAH TERSEDIA UNTUK ANALISIS MULTIMODAL & AI VIDEO CLIPPER]")
        appendLine("Gunakan pemahaman multimodal langsung pada video ini pada putaran awal (sudut kamera wide-shot vs close-up, siapa berbicara per detik, ekspresi, momen punchline/reveal/reaksi, genre & nada dominan). WAJIB langsung catat ringkasan editorial terstruktur ke `emergent_plan.designContract` (archetype, framing per-shot + pilihan `wideShotLayout` `'grid-2'|'grid-3'|'contain'` saat 2–3+ orang, daftar detik punchline/reveal/reaksi yang WAJIB masuk potongan, `captionStyle`, font, serta path BGM & SFX siap pakai dari `src/remotion/audioCatalog.ts`) karena referensi mentah otomatis diringkas setelah putaran awal untuk menghemat token.")
        appendLine("LANGKAH CEPAT END-TO-END (JANGAN BERHENTI DI STILL / JANGAN TANYA KLARIFIKASI ULANG): gunakan `sandbox_video_clipper` (`upload_attachment` -> `probe` -> `transcribe` -> `cut_clip` -> **jika multi-segmen/`trimSilences=true`, wajib `transcribe` ulang langsung pada `public/clips/<out>.mp4` dengan `shiftByStartSec=false` agar auto-caption 100% sinkron!** -> `detect_scenes` + `track_faces`) -> **cocokkan `DEFAULT_VIDEO_PROPS.aspect` + `clip.aspect` + `layoutMode` dengan `probe.suggestedAspect`/`probe.suggestedLayoutMode` kecuali user meminta rasio/platform target tertentu** -> tempel `reframe` hasil `track_faces` (memuat `faces[]` per pembicara, `wideShotRanges` otomatis `faceCount >= 2`, dan `wideShotLayout` `'grid-3'|'grid-2'|'contain'`) ke `DEFAULT_EDL` + pecah/poles beat editorial (jangan biarkan 1 segmen datar panjang tanpa `zoomEvents`/`videoEffects`/`kineticTitles`/`sfxEvents`) -> `workspace_verify_project` -> 2–3 still QA -> **WAJIB render MP4 final nyata `sandbox_render_remotion(renderType=\"video\", compositionId=\"MainVideo\", scale=1.0, muted=false)`**. JANGAN memaksa `9:16` bila video asli landscape dan user tidak meminta vertikal. JANGAN menyuruh user mengunggah ulang secara manual dan JANGAN menyalin base64 video ke kode.")
        for (att in videoAttachments) {
            val sizeLabel = if (att.size > 0L) StudioFormatUtils.formatBytes(att.size) else "ukuran tidak diketahui"
            val durLabel = att.durationSec?.takeIf { it > 0 }?.let { ", ~${it}s" }.orEmpty()
            val name = att.name.ifBlank { "video.mp4" }
            appendLine("- attachmentId=`${att.id}` | name=`$name` | mime=`${att.mimeType}` | size=$sizeLabel$durLabel")
        }
    }.trimEnd()
}

private val RAW_VIDEO_EDIT_INTENT_REGEX = Regex(
    """(?:\b(?:edit(?:kan|in)?|potong(?:kan|in)?|clip(?:ping)?|klip(?:ping)?|cut|trim|olah)\b.{0,45}\b(?:video\s+mentah|mentah(?:an)?|rekaman|footage|podcast|vlog|raw|file\s+video|video\s+(?:gua|aku|saya|ini))\b)|(?:\b(?:video\s+mentah|raw\s+(?:video|footage)|ai\s+video\s+clipper|clipper\s+video|potong\s+podcast|clip\s+podcast)\b)""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

internal fun buildMissingRawVideoGateHint(
    userMessagesText: String,
    videoAttachments: List<Attachment>,
): String {
    if (videoAttachments.isNotEmpty()) return ""
    if (!RAW_VIDEO_EDIT_INTENT_REGEX.containsMatchIn(userMessagesText)) return ""
    return buildString {
        appendLine("[GATE WAJIB — FILE VIDEO MENTAH BELUM DILAMPIRKAN]")
        appendLine("User meminta mengedit/memotong video mentah, tetapi **belum ada file video mentah yang dilampirkan** di percakapan ini.")
        appendLine("1) Jika mode layout (`social` vs `standard`) belum dipilih, selesaikan klarifikasi 1× terlebih dahulu via `emergent_ask_clarification`.")
        appendLine("2) **DILARANG** memanggil `emergent_plan(action=\"set\")`, `workspace_init_project`, atau `sandbox_video_clipper(action=\"upload_attachment\")` sebelum file video benar-benar dilampirkan.")
        appendLine("3) Hentikan giliran dengan sopan dan minta user mengunggah/melampirkan file video mentahnya terlebih dahulu.")
    }.trimEnd()
}

internal fun buildCombinedInMemoryFileMap(
    runtime: HarnessRuntime,
    ws: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
): Map<String, String> {
    val combined = LinkedHashMap<String, String>()
    attachmentFiles.forEach { (k, v) -> combined[k] = v }
    githubProject?.pinnedFiles?.forEach { pf ->
        if (pf.content.isNotBlank()) combined[WorkspaceEngine.normalizeWorkspacePath(pf.path)] = pf.content
    }
    githubProject?.let { proj ->
        runtime.gitHubClient.getCachedFilesForRepo(proj.owner, proj.repo, proj.branch).forEach { (p, txt) ->
            combined[WorkspaceEngine.normalizeWorkspacePath(p)] = txt
        }
    }
    ws?.files?.forEach { (p, wf) ->
        combined[WorkspaceEngine.normalizeWorkspacePath(p)] = wf.content
    }
    return combined
}

internal suspend fun buildPreFlightCodeHints(
    runtime: HarnessRuntime,
    prompt: String,
    workspace: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
): String {
    val inMemory = buildCombinedInMemoryFileMap(runtime, workspace, githubProject, attachmentFiles)
    val treePaths = ((workspace?.vmFileTree.orEmpty()) + (githubProject?.treePaths.orEmpty())).distinct()
    val candidates = WorkspaceToolHelpers.extractPreFlightQueryCandidates(prompt)
    val symbolLines = linkedSetOf<String>()
    val hitLines = linkedSetOf<String>()
    val fileLines = linkedSetOf<String>()
    val archMap = workspace?.files?.let { filesMap ->
        if (filesMap.isNotEmpty() || treePaths.isNotEmpty()) {
            WorkspaceToolHelpers.buildWorkspaceArchitectureMap(filesMap, treePaths, maxEntries = 20)
        } else {
            ""
        }
    }.orEmpty()

    if (candidates.isNotEmpty()) {
        withTimeoutOrNull(1800L) {
            for (cand in candidates.take(4)) {
                val localRep = WorkspaceToolHelpers.locateInFiles(
                    query = cand,
                    files = inMemory,
                    treePaths = treePaths,
                    kind = "all",
                    maxHits = 8,
                )
                localRep.symbolHits.take(4).forEach { sp ->
                    symbolLines.add("- ${sp.path}:L${sp.startLine}-L${sp.endLine} (${sp.kind} ${sp.name})")
                }
                localRep.lineHits.take(4).forEach { h ->
                    val enc = h.enclosingSymbol?.let { " di $it" }.orEmpty()
                    hitLines.add("- ${h.path}:L${h.line}$enc")
                }
                localRep.fileHits.take(4).forEach { f ->
                    fileLines.add("- $f")
                }
            }

            val sbId = workspace?.daytonaSandboxId
            val vmHasMore = !sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank() &&
                (workspace.vmFileTree.size > workspace.files.size || symbolLines.isEmpty())
            if (vmHasMore) {
                val vmResults = coroutineScope {
                    candidates.take(2).map { cand ->
                        async {
                            runtime.daytonaClient.locateCodeInSandbox(
                                sandboxId = sbId,
                                query = cand,
                                kind = "all",
                                includeSnippet = false,
                                apiKey = settings.daytonaApiKey,
                                apiUrl = settings.daytonaApiUrl,
                            )
                        }
                    }.awaitAll()
                }
                vmResults.forEach { res ->
                    res.onSuccess { rawJson ->
                        runCatching {
                            val obj = JSONObject(rawJson)
                            val syms = obj.optJSONArray("symbolHits") ?: JSONArray()
                            for (i in 0 until minOf(syms.length(), 4)) {
                                val s = syms.optJSONObject(i) ?: continue
                                symbolLines.add(
                                    "- ${s.optString("path")}:L${s.optInt("startLine")}-L${s.optInt("endLine")} (${s.optString("kind")} ${s.optString("name")})",
                                )
                            }
                            val lh = obj.optJSONArray("lineHits") ?: JSONArray()
                            for (i in 0 until minOf(lh.length(), 4)) {
                                val h = lh.optJSONObject(i) ?: continue
                                val enc = h.optString("enclosingSymbol").takeIf { it.isNotBlank() }?.let { " di $it" }.orEmpty()
                                hitLines.add("- ${h.optString("path")}:L${h.optInt("line")}$enc")
                            }
                        }
                    }
                }
            }
        }
    }

    if (symbolLines.isEmpty() && hitLines.isEmpty() && fileLines.isEmpty() && archMap.isBlank()) return ""
    return buildString {
        if (archMap.isNotBlank()) {
            appendLine(archMap)
            appendLine()
        }
        if (symbolLines.isNotEmpty() || hitLines.isNotEmpty() || fileLines.isNotEmpty()) {
            appendLine("[PRE-FLIGHT CODE LOCATION HINTS — LOKASI BARIS TERVERIFIKASI]")
            appendLine("Kandidat simbol/fitur dari prompt user: ${candidates.joinToString(", ")}")
            if (symbolLines.isNotEmpty()) {
                appendLine("Simbol:")
                symbolLines.take(10).forEach { appendLine(it) }
            }
            if (hitLines.isNotEmpty()) {
                appendLine("Baris cocok:")
                hitLines.take(10).forEach { appendLine(it) }
            }
            if (fileLines.isNotEmpty()) {
                appendLine("File kandidat:")
                fileLines.take(8).forEach { appendLine(it) }
            }
            appendLine("Gunakan `code_trace_feature(query=...)` untuk memetakan graf ketergantungan lintas file, `workspace_read_files` (support `symbolName` & `outlineOnly`) untuk membaca simbol/outline di file ribuan baris, atau `code_locate` untuk mencari definisi & tree file.")
        }
    }.trim()
}
