package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun GeminiEngine.executeWave2HarnessTool(
    name: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    preferredModel: String,
    checkpointStore: WorkspaceCheckpointStore?,
    vmBuildPassed: Boolean = false,
    deferVmSync: Boolean = false,
    isParallelWorker: Boolean = false,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
    onToolEvent: (com.adamstudio.workspace.data.model.ToolTraceItem) -> Unit = {},
): AgentToolResult? {
    suspend fun handleCheckpoint(): AgentToolResult {
        val store = checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Checkpoint tidak tersedia"),
            )
        val label = args.optString("label", "safe-checkpoint").trim().ifBlank { "safe-checkpoint" }
        val snap = store.saveCheckpoint(label = label, ws = ws, autoCreated = false)
        val allList = JSONArray().apply {
            store.listCheckpoints().forEach { s ->
                put(
                    JSONObject()
                        .put("id", s.id)
                        .put("label", s.label)
                        .put("fileCount", s.files.size)
                        .put("autoCreated", s.autoCreated),
                )
            }
        }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("checkpointId", snap.id)
                .put("label", snap.label)
                .put("fileCount", snap.files.size)
                .put("checkpoints", allList)
                .put("summary", "Checkpoint '${snap.id}' (${snap.label}, ${snap.files.size} file) tersimpan"),
        )
    }

    fun handleDiff(): AgentToolResult {
        val store = checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Diff tidak tersedia"),
            )
        val against = args.optString("against", WorkspaceCheckpointStore.BASELINE_ID).ifBlank {
            WorkspaceCheckpointStore.BASELINE_ID
        }
        val filterPath = if (args.has("path") && !args.isNull("path")) {
            args.optString("path").trim().takeIf { it.isNotBlank() }
        } else {
            null
        }
        val diff = store.diffAgainst(target = against, currentWs = ws, filterPath = filterPath)
        return AgentToolResult(diff.ok, diff.toJson())
    }

    suspend fun handleRollback(): AgentToolResult {
        val store = checkpointStore
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Checkpoint store hanya tersedia di sesi agent aktif.")
                    .put("summary", "Rollback tidak tersedia"),
            )
        val targetId = args.optString("checkpointId").trim()
            .ifBlank { args.optString("target").trim() }
            .ifBlank { "last_checkpoint" }
        val pathsFilter = args.optJSONArray("paths")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                if (arr.isNull(idx)) null else arr.optString(idx).trim().takeIf { it.isNotBlank() }
            }
        }
        onStatus("Memulihkan workspace ke checkpoint '$targetId'…")
        val rollback = store.rollbackTo(target = targetId, currentWs = ws, pathsFilter = pathsFilter)
        val resJson = rollback.toJson()
        if (rollback.ok && rollback.changed) {
            val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                ws = rollback.restoredWorkspace.copy(vmBacked = false),
                settings = settings,
                onStatus = onStatus,
                forceFull = true,
            )
            onWorkspaceUpdate(syncedWs)
            resJson.put("vmSynced", syncedWs.vmBacked)
            if (vmWarn != null) resJson.put("vmSyncWarning", vmWarn)
        }
        return AgentToolResult(rollback.ok, resJson)
    }

    fun handleMemoryRead(): AgentToolResult {
        val snap = ProjectMemoryEngine.readMemory(ws, githubProject)
        return AgentToolResult(true, snap.toJson())
    }

    suspend fun handleMemoryUpdate(): AgentToolResult {
        val category = args.optString("category", "conventions").ifBlank { "conventions" }
        val note = if (args.has("note") && !args.isNull("note")) args.optString("note") else ""
        val verifiedCmd = if (args.has("verifiedCommand") && !args.isNull("verifiedCommand")) {
            args.optString("verifiedCommand").takeIf { it.isNotBlank() }
        } else {
            null
        }
        return ProjectMemoryEngine.upsertProjectMemory(
            ws = ws,
            category = category,
            note = note,
            verifiedCommand = verifiedCmd,
        ).fold(
            onSuccess = { res ->
                if (deferVmSync) {
                    onWorkspaceUpdate(res.updatedWorkspace)
                    AgentToolResult(
                        true,
                        res.toJson()
                            .put("vmSynced", false)
                            .put("vmSyncDeferred", true),
                    )
                } else {
                    val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                        ws = res.updatedWorkspace,
                        settings = settings,
                        onStatus = onStatus,
                    )
                    onWorkspaceUpdate(syncedWs)
                    val outJson = res.toJson().put("vmSynced", syncedWs.vmBacked)
                    if (vmWarn != null) outJson.put("vmSyncWarning", vmWarn)
                    AgentToolResult(true, outJson)
                }
            },
            onFailure = { err ->
                AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", err.message ?: "Gagal memperbarui project memory")
                        .put("summary", "Update memory gagal"),
                )
            },
        )
    }

    return when (name) {
        "workspace_snapshot" -> {
            val action = args.optString("action").trim().lowercase().ifBlank {
                when {
                    args.has("checkpointId") || args.has("target") -> "rollback"
                    args.has("label") -> "checkpoint"
                    else -> "diff"
                }
            }
            when (action) {
                "checkpoint" -> handleCheckpoint()
                "diff" -> handleDiff()
                "rollback" -> handleRollback()
                else -> AgentToolResult(
                    false,
                    JSONObject().put("ok", false).put("error", "Action workspace_snapshot tidak dikenal: '$action'. Gunakan checkpoint, diff, atau rollback."),
                )
            }
        }

        "workspace_checkpoint" -> handleCheckpoint()
        "workspace_diff" -> handleDiff()
        "workspace_rollback" -> handleRollback()

        "project_memory" -> {
            val action = args.optString("action").trim().lowercase().ifBlank {
                if (args.has("note") && args.optString("note").isNotBlank()) "update" else "read"
            }
            when (action) {
                "read" -> handleMemoryRead()
                "update" -> handleMemoryUpdate()
                else -> AgentToolResult(
                    false,
                    JSONObject().put("ok", false).put("error", "Action project_memory tidak dikenal: '$action'. Gunakan read atau update."),
                )
            }
        }

        "project_memory_read" -> handleMemoryRead()
        "project_memory_update" -> handleMemoryUpdate()

        "workspace_self_review" -> {
            val forbidGradients = com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt)
            val allowMultiStop = !forbidGradients &&
                com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt)
            val report = WorkspaceSelfReviewEngine.analyze(
                ws = ws,
                vmBuildPassed = vmBuildPassed,
                allowGradients = !forbidGradients || allowMultiStop,
                forbidGradients = forbidGradients,
            )
            AgentToolResult(report.ok, report.toJson())
        }

        "generate_web_asset" -> {
            val forbidGradients = com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt)
            val allowGradients = !forbidGradients
            val kind = args.optString("kind", "illustration").trim().lowercase().ifBlank { "illustration" }
            val prompt = args.optString("prompt", "").trim().ifBlank { latestUserPrompt.take(120) }
            val title = args.optString("title", ws.plan?.title.orEmpty()).trim()
            val rawTarget = args.optString("targetPath", "").trim()
            val rawFormat = args.optString("format", "").trim().lowercase()
            val targetExt = rawTarget.substringAfterLast('.', "").lowercase()
            val format = when {
                rawFormat.isNotBlank() -> rawFormat
                targetExt in setOf("png", "webp", "jpg", "jpeg") -> "raster"
                else -> "svg"
            }
            val primaryColor = args.optString("primaryColor", "").trim().takeIf { it.isNotBlank() }
            val secondaryColor = args.optString("secondaryColor", "").trim().takeIf { it.isNotBlank() }
            val bgColor = args.optString("bgColor", "").trim().takeIf { it.isNotBlank() }
            val aspectRatio = args.optString("aspectRatio", if (kind in setOf("logo", "icon", "favicon", "avatar")) "1:1" else "16:9")

            var resolvedFormat = "svg"
            var finalContent: String
            var rasterFallbackNote: String? = null
            var fallbackUsed = false

            if (format == "raster" && !settings.demoMode && settings.apiKey.isNotBlank()) {
                onStatus("Menghasilkan aset gambar raster ($kind)…")
                val rasterRes = generateRasterImageImpl(
                    prompt = prompt,
                    aspectRatio = aspectRatio,
                    rawApiKeys = settings.apiKey,
                    geminiBaseUrl = settings.geminiBaseUrl,
                    preferredImageModel = ModelCatalog.DEFAULT_IMAGE_MODEL_ID,
                )
                if (rasterRes.isSuccess) {
                    val (rawMime, rawB64) = rasterRes.getOrThrow()
                    val compressed = runCatching {
                        com.adamstudio.workspace.domain.StudioImageCompressor.compressBase64ImageToWebp(
                            base64Data = rawB64,
                            sourceMime = rawMime,
                            maxLongestSidePx = 1600,
                            maxTargetBytes = 420_000,
                        )
                    }.getOrNull()
                    val finalMime = compressed?.mimeType ?: rawMime
                    val finalB64 = compressed?.base64 ?: rawB64
                    resolvedFormat = when {
                        finalMime.contains("webp", ignoreCase = true) -> "webp"
                        finalMime.contains("jpeg", ignoreCase = true) || finalMime.contains("jpg", ignoreCase = true) -> "jpg"
                        else -> "png"
                    }
                    finalContent = "data:$finalMime;base64,$finalB64"
                } else {
                    fallbackUsed = true
                    rasterFallbackNote = "Fallback ke SVG berlapis (${rasterRes.exceptionOrNull()?.message?.take(70) ?: "model gambar tidak tersedia"})"
                    finalContent = com.adamstudio.workspace.domain.WebAssetGenerator.buildBespokeSvg(
                        kind = kind,
                        prompt = prompt,
                        title = title,
                        primaryColor = primaryColor,
                        secondaryColor = secondaryColor,
                        bgColor = bgColor,
                        aspectRatio = aspectRatio,
                        allowGradients = allowGradients,
                    )
                }
            } else {
                if (format == "raster") {
                    fallbackUsed = true
                    rasterFallbackNote = "Fallback ke SVG (API key kosong atau mode demo)"
                }
                onStatus("Merancang aset vektor SVG ($kind)…")
                finalContent = com.adamstudio.workspace.domain.WebAssetGenerator.buildBespokeSvg(
                    kind = kind,
                    prompt = prompt,
                    title = title,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    bgColor = bgColor,
                    aspectRatio = aspectRatio,
                    allowGradients = allowGradients,
                )
            }

            val requestedExt = if (format == "raster" && targetExt in setOf("png", "webp", "jpg", "jpeg")) {
                if (targetExt == "jpeg") "jpg" else targetExt
            } else if (format == "raster") {
                "png"
            } else {
                "svg"
            }
            val requestedNormalized = if (rawTarget.isNotBlank()) {
                com.adamstudio.workspace.domain.WebAssetGenerator.normalizeAssetPath(rawTarget, kind, requestedExt)
            } else {
                ""
            }
            val actualPath = com.adamstudio.workspace.domain.WebAssetGenerator.normalizeAssetPath(rawTarget, kind, resolvedFormat)
            val pathChanged = requestedNormalized.isNotBlank() && requestedNormalized != actualPath
            val rawNextWs = com.adamstudio.workspace.domain.WorkspaceEngine.upsertWorkspaceFile(ws, actualPath, finalContent)
            val (syncedWs, vmWarn) = if (deferVmSync) {
                rawNextWs to null
            } else {
                syncWorkspaceWriteThroughToVm(
                    ws = rawNextWs,
                    settings = settings,
                    onStatus = onStatus,
                )
            }
            onWorkspaceUpdate(syncedWs)
            val publicUrl = if (actualPath.startsWith("public/")) "/" + actualPath.removePrefix("public/") else "/$actualPath"
            val out = JSONObject()
                .put("ok", true)
                .put("path", actualPath)
                .put("publicUrl", publicUrl)
                .put("kind", kind)
                .put("format", resolvedFormat)
                .put("bytes", finalContent.length)
                .put("fallbackUsed", fallbackUsed)
                .put("pathChanged", pathChanged)
                .put("vmSynced", if (deferVmSync) false else syncedWs.vmBacked)
                .put("summary", "Generated $resolvedFormat asset at $actualPath")
            if (requestedNormalized.isNotBlank()) out.put("requestedPath", requestedNormalized)
            if (pathChanged) {
                val reason = if (fallbackUsed) "generasi raster gagal (fallback SVG)" else "kompresi/format output berubah ke .$resolvedFormat"
                out.put("warning", "Path aset berubah dari '$requestedNormalized' menjadi '$actualPath' karena $reason. Wajib gunakan '$publicUrl' di semua referensi <img src>!")
            }
            if (deferVmSync) out.put("vmSyncDeferred", true)
            if (rasterFallbackNote != null) out.put("note", rasterFallbackNote)
            if (vmWarn != null) out.put("vmSyncWarning", vmWarn)
            AgentToolResult(true, out)
        }

        "generate_remotion_audio" -> {
            val kind = args.optString("kind", "bgm").trim().lowercase().ifBlank { "bgm" }
            val defaultStyle = when (kind) {
                "sfx" -> "whoosh"
                "voiceover", "tts", "narration" -> "narration"
                else -> "tech-pulse"
            }
            val style = args.optString("style", defaultStyle).trim().lowercase().ifBlank { defaultStyle }
            val rawTarget = args.optString("targetPath", "").trim().takeIf { it.isNotBlank() }
            val durationSec = args.optDouble("durationSec", if (kind == "sfx") 0.55 else 8.0)
            val fps = args.optInt("fps", 30).coerceIn(15, 60)
            val generateCaptionsTs = args.optBoolean("generateCaptionsTs", kind in setOf("voiceover", "tts", "narration"))

            val generated = when (kind) {
                "voiceover", "tts", "narration" -> {
                    val scriptText = args.optString("text", "").trim()
                    if (scriptText.isBlank()) {
                        return AgentToolResult(
                            false,
                            JSONObject()
                                .put("ok", false)
                                .put("error", "Parameter 'text' wajib diisi untuk kind='voiceover'.")
                                .put("summary", "Naskah voiceover kosong"),
                        )
                    }
                    val voiceName = args.optString("voiceName", "Kore").trim().ifBlank { "Kore" }
                    onStatus("Menghasilkan voiceover AI ($voiceName)…")
                    val ttsRes = if (settings.apiKey.isNotBlank() && !settings.demoMode) {
                        generateVoiceoverWav(
                            scriptText = scriptText,
                            voiceName = voiceName,
                            rawApiKeys = settings.apiKey,
                            geminiBaseUrl = settings.geminiBaseUrl,
                        )
                    } else {
                        Result.failure(IllegalStateException("Gemini API key kosong atau mode demo."))
                    }
                    var usedSource = "gemini-tts:$voiceName"
                    val (wavBytes, wavMime) = if (ttsRes.isSuccess) {
                        ttsRes.getOrThrow()
                    } else {
                        val offlineBytes = offlineTtsFallback?.invoke(scriptText)?.takeIf { it.size > 44 }
                        if (offlineBytes != null) {
                            usedSource = "android-tts:offline"
                            offlineBytes to "audio/wav"
                        } else {
                            val errMsg = ttsRes.exceptionOrNull()?.message ?: "Gagal memanggil Gemini TTS."
                            return AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("error", errMsg)
                                    .put("summary", "Voiceover TTS gagal: ${errMsg.take(80)}"),
                            )
                        }
                    }
                    val path = com.adamstudio.workspace.domain.RemotionAudioGenerator.normalizeAudioPath(
                        rawPath = rawTarget,
                        kind = "voiceover",
                        styleOrName = voiceName,
                        ext = "wav",
                    )
                    val estDuration = com.adamstudio.workspace.domain.RemotionAudioGenerator.estimateWavDurationSec(
                        wavBytes = wavBytes,
                        fallbackRate = 24_000,
                    )
                    val cues = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildWordCaptionCues(
                        text = scriptText,
                        durationSec = estDuration,
                        wavBytes = wavBytes,
                    )
                    com.adamstudio.workspace.domain.GeneratedRemotionAudio(
                        path = path,
                        publicUrl = "/" + path.removePrefix("public/"),
                        staticFileArg = com.adamstudio.workspace.domain.RemotionAudioGenerator.toStaticFileArg(path),
                        mimeType = wavMime.ifBlank { "audio/wav" },
                        wavBytes = wavBytes,
                        dataUri = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildAudioDataUri(wavBytes, wavMime.ifBlank { "audio/wav" }),
                        durationSec = estDuration,
                        sampleRate = 24_000,
                        source = usedSource,
                        captions = cues,
                    )
                }
                "sfx" -> {
                    onStatus("Mensintesis efek suara SFX ($style)…")
                    com.adamstudio.workspace.domain.RemotionAudioGenerator.generateSfxTrack(
                        style = style,
                        targetPath = rawTarget,
                    )
                }
                else -> {
                    onStatus("Mensintesis musik latar BGM ($style)…")
                    com.adamstudio.workspace.domain.RemotionAudioGenerator.generateBgmTrack(
                        style = style,
                        durationSec = durationSec,
                        targetPath = rawTarget,
                    )
                }
            }

            var rawNextWs = com.adamstudio.workspace.domain.WorkspaceEngine.upsertWorkspaceFile(
                ws,
                generated.path,
                generated.dataUri,
            )
            val durationFrames = kotlin.math.ceil(generated.durationSec * fps).toInt().coerceAtLeast(15)
            var captionsPath: String? = null
            if (generated.captions.isNotEmpty() && generateCaptionsTs) {
                val capPath = "src/remotion/captions.ts"
                val capTs = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildCaptionsTsFile(
                    cues = generated.captions,
                    fps = fps,
                    audioPath = generated.staticFileArg,
                    durationFrames = durationFrames,
                )
                rawNextWs = com.adamstudio.workspace.domain.WorkspaceEngine.upsertWorkspaceFile(rawNextWs, capPath, capTs)
                captionsPath = capPath
            } else if (kind !in setOf("sfx", "voiceover", "tts", "narration")) {
                val existingTypes = rawNextWs.files["src/remotion/types.ts"]?.content
                if (existingTypes != null) {
                    val updatedTypes = com.adamstudio.workspace.domain.RemotionAudioGenerator.updateBgmPathInTypesTs(
                        typesTsContent = existingTypes,
                        bgmStaticFileArg = generated.staticFileArg,
                    )
                    if (updatedTypes != existingTypes) {
                        rawNextWs = com.adamstudio.workspace.domain.WorkspaceEngine.upsertWorkspaceFile(
                            rawNextWs,
                            "src/remotion/types.ts",
                            updatedTypes,
                        )
                    }
                }
            }
            val (syncedWs, vmWarn) = if (deferVmSync) {
                rawNextWs to null
            } else {
                syncWorkspaceWriteThroughToVm(
                    ws = rawNextWs,
                    settings = settings,
                    onStatus = onStatus,
                )
            }
            onWorkspaceUpdate(syncedWs)
            val out = JSONObject()
                .put("ok", true)
                .put("path", generated.path)
                .put("publicUrl", generated.publicUrl)
                .put("staticFileArg", generated.staticFileArg)
                .put("kind", kind)
                .put("style", style)
                .put("mimeType", generated.mimeType)
                .put("bytes", generated.wavBytes.size)
                .put("durationSec", kotlin.math.round(generated.durationSec * 100.0) / 100.0)
                .put("durationFrames", durationFrames)
                .put("source", generated.source)
                .put("vmSynced", if (deferVmSync) false else syncedWs.vmBacked)
                .put("summary", "Generated $kind audio at ${generated.path} (${String.format(java.util.Locale.US, "%.1fs", generated.durationSec)})")
            if (captionsPath != null) {
                out.put("captionsPath", captionsPath)
                out.put("captionWordCount", generated.captions.size)
            }
            if (deferVmSync) out.put("vmSyncDeferred", true)
            if (vmWarn != null) out.put("vmSyncWarning", vmWarn)
            AgentToolResult(true, out)
        }

        "delegate_subagent" -> {
            val role = args.optString("role", "")
            val goal = args.optString("goal", "")
            val scopePaths = args.optJSONArray("scopePaths")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    if (arr.isNull(idx)) null else arr.optString(idx).trim().takeIf { it.isNotBlank() }
                }
            }.orEmpty()
            val maxRounds = if (args.has("maxRounds") && !args.isNull("maxRounds")) args.optInt("maxRounds", 5) else 5
            runIsolatedSubAgent(
                role = role,
                goal = goal,
                scopePaths = scopePaths,
                maxRounds = maxRounds,
                preferredModel = preferredModel,
                workspace = ws,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
                latestUserPrompt = latestUserPrompt,
                onUsage = onUsage,
                onStatus = onStatus,
                onWorkspaceUpdate = onWorkspaceUpdate,
                onToolEvent = onToolEvent,
                isParallelWorker = isParallelWorker,
                builderMode = builderMode,
            )
        }

        else -> null
    }
}
