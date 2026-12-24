package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.resolveSandboxHomeDir
import com.adamstudio.workspace.data.remote.transcribeVideoWithWhisperInSandbox
import com.adamstudio.workspace.domain.GeneratedRemotionAudio
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionCaptionCue
import com.adamstudio.workspace.domain.StudioImageCompressor
import com.adamstudio.workspace.domain.WebAssetGenerator
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.automation.syncWorkspaceWriteThroughToVm
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import org.json.JSONObject
import java.util.Locale

internal object GenerateWebAssetTool : HarnessTool {
    override val name: String = "generate_web_asset"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent) return false
        val explicitAssetRequest = Regex(
            """\b(logo|svg|ikon|icon|gambar|ilustrasi|asset|favicon|avatar|hero)\b""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(caps.effectivePrompt)
        if (caps.isHarnessBuilder && !caps.harnessHasWebUi) {
            return explicitAssetRequest
        }
        return !caps.isPureBackendTask || explicitAssetRequest
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "generate_web_asset",
        "Buat aset visual web (`format='raster'` untuk foto/gambar asli realistis via model gambar AI pengaturan user, mis. foto makanan, mobil, produk, interior, hero; atau `format='svg'` untuk logo, favicon, ikon, diagram, dan ilustrasi vektor) lalu simpan ke workspace & Daytona VM.",
        """{"type":"OBJECT","properties":{"targetPath":{"type":"STRING","description":"Path file aset tujuan, mis. 'public/assets/bakso-mercon.webp' untuk raster atau 'public/favicon.svg' untuk SVG."},"kind":{"type":"STRING","enum":["illustration","hero","logo","icon","avatar","favicon","pattern"],"description":"Jenis aset visual yang dibuat."},"prompt":{"type":"STRING","description":"Deskripsi konsep visual. Untuk format='raster', tulis prompt fotografi/realistis detail (subjek, komposisi, pencahayaan, latar) agar hasil menyerupai foto asli."},"format":{"type":"STRING","enum":["svg","raster"],"description":"Wajib 'raster' bila user memilih Gambar Asli / Foto AI (atau untuk foto makanan, mobil, produk katalog, hero foto); gunakan 'svg' bila user memilih Ilustrasi Vektor atau untuk logo/favicon/ikon/diagram. Jika dikosongkan, otomatis 'raster' untuk ekstensi .png/.webp/.jpg atau saat designContract menetapkan visualAssetStyle=raster."},"title":{"type":"STRING","description":"Nama brand/label aksesibel SVG."},"primaryColor":{"type":"STRING","description":"Warna aksen utama hex (mis. '#0EA5E9')."},"secondaryColor":{"type":"STRING","description":"Warna aksen sekunder hex."},"bgColor":{"type":"STRING","description":"Warna latar hex (wajib sesuaikan dengan tema terang/gelap aktif saat memakai format='svg' agar kontras kartu SVG adaptif)."},"aspectRatio":{"type":"STRING","enum":["1:1","16:9","4:3","3:2"]}},"required":["kind","prompt"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val kind = args.optString("kind", "illustration").ifBlank { "illustration" }
        val target = WorkspaceEngine.normalizeWorkspacePath(args.optString("targetPath")).ifBlank { "public/assets/$kind.svg" }
        return "$kind: $target"
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val settings = ctx.settings
        val forbidGradients = WorkspaceToolHelpers.isGradientForbiddenByUser(ctx.latestUserPrompt)
        val allowGradients = !forbidGradients
        val kind = args.optString("kind", "illustration").trim().lowercase().ifBlank { "illustration" }
        val prompt = args.optString("prompt", "").trim().ifBlank { ctx.latestUserPrompt.take(120) }
        val title = args.optString("title", ws.plan?.title.orEmpty()).trim()
        val rawTarget = args.optString("targetPath", "").trim()
        val rawFormat = args.optString("format", "").trim().lowercase()
        val targetExt = rawTarget.substringAfterLast('.', "").lowercase()
        val contractPrefersRaster = ws.plan?.designContract.orEmpty().let { dc ->
            Regex("""visualAssetStyle\s*[:=]\s*["']?raster\b""", RegexOption.IGNORE_CASE).containsMatchIn(dc)
        }
        val format = when {
            rawFormat in setOf("raster", "webp", "png", "jpg", "jpeg", "photo", "foto", "image") -> "raster"
            rawFormat.isNotBlank() -> rawFormat
            targetExt in setOf("png", "webp", "jpg", "jpeg") -> "raster"
            contractPrefersRaster && targetExt != "svg" && kind in setOf("hero", "illustration", "avatar") -> "raster"
            else -> "svg"
        }
        val primaryColor = args.optString("primaryColor", "").trim().takeIf { it.isNotBlank() }
        val secondaryColor = args.optString("secondaryColor", "").trim().takeIf { it.isNotBlank() }
        val bgColor = args.optString("bgColor", "").trim().takeIf { it.isNotBlank() }
        val aspectRatio = args.optString("aspectRatio", if (kind in setOf("logo", "icon", "favicon", "avatar")) "1:1" else "16:9")

        var resolvedFormat = "svg"
        val finalContent: String

        if (format == "raster") {
            val activeModelId = ModelCatalog.normalizeModelIdInput(settings.imageModelId)
                .ifBlank { ModelCatalog.DEFAULT_IMAGE_MODEL_ID }
            if (settings.demoMode || settings.apiKey.isBlank()) {
                val errMsg = if (settings.demoMode) {
                    "[$activeModelId] Generasi gambar raster AI tidak tersedia pada Demo Mode."
                } else {
                    "[$activeModelId] Gemini API Key belum diisi untuk menghasilkan gambar raster."
                }
                val errOut = JSONObject()
                    .put("ok", false)
                    .put("kind", kind)
                    .put("format", "raster")
                    .put("fallbackUsed", false)
                    .put("error", errMsg)
                    .put("note", errMsg)
                    .put("summary", errMsg.take(120))
                return AgentToolResult(false, errOut)
            }
            ctx.onStatus("Menghasilkan aset gambar raster ($kind)…")
            val rasterRes = SingleTurnAiService.generateRasterImage(
                runtime = ctx.runtime,
                prompt = prompt,
                aspectRatio = aspectRatio,
                rawApiKeys = settings.apiKey,
                geminiBaseUrl = settings.geminiBaseUrl,
                preferredImageModel = activeModelId,
            )
            if (rasterRes.isFailure) {
                val errMsg = rasterRes.exceptionOrNull()?.message?.take(260)
                    ?: "[$activeModelId] Model gambar tidak mengembalikan gambar."
                val errOut = JSONObject()
                    .put("ok", false)
                    .put("kind", kind)
                    .put("format", "raster")
                    .put("modelId", activeModelId)
                    .put("fallbackUsed", false)
                    .put("error", errMsg)
                    .put("note", errMsg)
                    .put("summary", "Generate gambar raster gagal (${errMsg.take(90)})")
                return AgentToolResult(false, errOut)
            }
            val (rawMime, rawB64) = rasterRes.getOrThrow()
            val compressed = runCatching {
                StudioImageCompressor.compressBase64ImageToWebp(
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
            ctx.onStatus("Merancang aset vektor SVG ($kind)…")
            finalContent = WebAssetGenerator.buildBespokeSvg(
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
            "webp"
        } else {
            "svg"
        }
        val requestedNormalized = if (rawTarget.isNotBlank()) {
            WebAssetGenerator.normalizeAssetPath(rawTarget, kind, requestedExt)
        } else {
            ""
        }
        val actualPath = WebAssetGenerator.normalizeAssetPath(rawTarget, kind, resolvedFormat)
        val pathChanged = requestedNormalized.isNotBlank() && requestedNormalized != actualPath
        val rawNextWs = WorkspaceEngine.upsertWorkspaceFile(ws, actualPath, finalContent)
        val (syncedWs, vmWarn) = if (ctx.deferVmSync) {
            rawNextWs to null
        } else {
            syncWorkspaceWriteThroughToVm(
                runtime = ctx.runtime,
                ws = rawNextWs,
                settings = settings,
                onStatus = ctx.onStatus,
            )
        }
        ctx.onWorkspaceUpdate(syncedWs)
        val publicUrl = if (actualPath.startsWith("public/")) "/" + actualPath.removePrefix("public/") else "/$actualPath"
        val out = JSONObject()
            .put("ok", true)
            .put("path", actualPath)
            .put("publicUrl", publicUrl)
            .put("kind", kind)
            .put("format", resolvedFormat)
            .put("bytes", finalContent.length)
            .put("fallbackUsed", false)
            .put("pathChanged", pathChanged)
            .put("vmSynced", if (ctx.deferVmSync) false else syncedWs.vmBacked)
            .put("summary", "Generated $resolvedFormat asset at $actualPath")
        if (requestedNormalized.isNotBlank()) out.put("requestedPath", requestedNormalized)
        if (pathChanged) {
            out.put(
                "warning",
                "Path aset berubah dari '$requestedNormalized' menjadi '$actualPath' karena kompresi/format output menjadi .$resolvedFormat. Wajib gunakan '$publicUrl' di semua referensi <img src>!",
            )
        }
        if (ctx.deferVmSync) out.put("vmSyncDeferred", true)
        if (vmWarn != null) out.put("vmSyncWarning", vmWarn)
        return AgentToolResult(true, out)
    }
}

internal object GenerateRemotionAudioTool : HarnessTool {
    override val name: String = "generate_remotion_audio"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent) return false
        val hasRemotionWorkspace = caps.workspace != null &&
            hasRemotionProjectManifest(caps.workspace.files, caps.workspace.vmFileTree)
        return caps.isReanimate || hasRemotionWorkspace || Regex(
            """\b(remotion|reanimate|render\s*(mp4|video|webm|gif)|npx\s+remotion)\b""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(caps.effectivePrompt)
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "generate_remotion_audio",
        "Buat file audio WAV siap-pakai untuk video Remotion (`bgm` musik latar ritmis, `sfx` efek suara komedi/berita/transisi/dramatis, atau `voiceover` narasi Gemini TTS + timing captions otomatis di `src/remotion/captions.ts`) dan simpan langsung ke `public/audio/` serta sinkronkan ke VM sebagai biner WAV asli untuk `<Audio src={staticFile(...)} />`.",
        """{"type":"OBJECT","properties":{"kind":{"type":"STRING","enum":["bgm","sfx","voiceover"],"description":"Jenis audio: 'bgm' (musik latar loop), 'sfx' (efek suara singkat), atau 'voiceover' (narasi suara AI TTS + subtitle timing)."},"style":{"type":"STRING","enum":["tech-pulse","cinematic-rise","lofi-chill","upbeat-pop","comedy-quirky","investigative-tension","motivation-piano-drive","whoosh","pop","chime","bass-drop","tick","vine-boom","record-scratch","sad-deflate","rimshot","censor-bleep","news-stinger","typewriter-tick","camera-shutter","highlight-swish","cinematic-riser","sub-impact","heartbeat-pulse"],"description":"Untuk kind='bgm': tech-pulse|cinematic-rise|lofi-chill|upbeat-pop|comedy-quirky|investigative-tension|motivation-piano-drive. Untuk kind='sfx': whoosh|pop|chime|bass-drop|tick|vine-boom|record-scratch|sad-deflate|rimshot|censor-bleep|news-stinger|typewriter-tick|camera-shutter|highlight-swish|cinematic-riser|sub-impact|heartbeat-pulse."},"text":{"type":"STRING","description":"Wajib jika kind='voiceover': naskah narasi voiceover yang akan diucapkan oleh Gemini TTS."},"voiceName":{"type":"STRING","enum":["Kore","Puck","Charon","Fenrir","Aoede","Zephyr"],"description":"Karakter suara Gemini TTS untuk voiceover (default 'Kore')."},"durationSec":{"type":"NUMBER","description":"Durasi target detik untuk bgm/sfx (bgm 2-30 detik, default 8.0; sfx 0.14-1.5 detik)."},"targetPath":{"type":"STRING","description":"Opsional: path tujuan di workspace, mis. 'public/audio/bgm-custom.wav' atau 'public/audio/vo-intro.wav'."},"generateCaptionsTs":{"type":"BOOLEAN","description":"Default true untuk voiceover: otomatis buat/update 'src/remotion/captions.ts' berisi timing kata & frame."},"fps":{"type":"INTEGER","description":"FPS target untuk kalkulasi frame captions (default 30)."}},"required":["kind"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val kind = args.optString("kind", "bgm").ifBlank { "bgm" }
        val style = args.optString("style", "").ifBlank { kind }
        val target = WorkspaceEngine.normalizeWorkspacePath(args.optString("targetPath")).ifBlank { "public/audio/$kind-$style.wav" }
        return "$kind: $target"
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val settings = ctx.settings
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

        val voiceoverScriptText = if (kind in setOf("voiceover", "tts", "narration")) {
            args.optString("text", "").trim()
        } else {
            ""
        }
        val generated = when (kind) {
            "voiceover", "tts", "narration" -> {
                val scriptText = voiceoverScriptText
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
                ctx.onStatus("Menghasilkan voiceover AI ($voiceName)…")
                val ttsRes = if (settings.apiKey.isNotBlank() && !settings.demoMode) {
                    SingleTurnAiService.generateVoiceoverWav(
                        runtime = ctx.runtime,
                        scriptText = scriptText,
                        voiceName = voiceName,
                        rawApiKeys = settings.apiKey,
                        geminiBaseUrl = settings.geminiBaseUrl,
                        preferredTtsModel = settings.ttsModelId.ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID },
                    )
                } else {
                    Result.failure(IllegalStateException("Gemini API key kosong atau mode demo."))
                }
                var usedSource = "gemini-tts:$voiceName"
                val (wavBytes, wavMime) = if (ttsRes.isSuccess) {
                    ttsRes.getOrThrow()
                } else {
                    val offlineBytes = ctx.offlineTtsFallback?.invoke(scriptText)?.takeIf { it.size > 44 }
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
                val path = RemotionAudioGenerator.normalizeAudioPath(
                    rawPath = rawTarget,
                    kind = "voiceover",
                    styleOrName = voiceName,
                    ext = "wav",
                )
                val estDuration = RemotionAudioGenerator.estimateWavDurationSec(
                    wavBytes = wavBytes,
                    fallbackRate = 24_000,
                )
                val cues = RemotionAudioGenerator.buildWordCaptionCues(
                    text = scriptText,
                    durationSec = estDuration,
                    wavBytes = wavBytes,
                )
                GeneratedRemotionAudio(
                    path = path,
                    publicUrl = "/" + path.removePrefix("public/"),
                    staticFileArg = RemotionAudioGenerator.toStaticFileArg(path),
                    mimeType = wavMime.ifBlank { "audio/wav" },
                    wavBytes = wavBytes,
                    dataUri = RemotionAudioGenerator.buildAudioDataUri(wavBytes, wavMime.ifBlank { "audio/wav" }),
                    durationSec = estDuration,
                    sampleRate = 24_000,
                    source = usedSource,
                    captions = cues,
                )
            }
            "sfx" -> {
                ctx.onStatus("Mensintesis efek suara SFX ($style)…")
                RemotionAudioGenerator.generateSfxTrack(
                    style = style,
                    targetPath = rawTarget,
                )
            }
            else -> {
                ctx.onStatus("Mensintesis musik latar BGM ($style)…")
                RemotionAudioGenerator.generateBgmTrack(
                    style = style,
                    durationSec = durationSec,
                    targetPath = rawTarget,
                )
            }
        }

        var rawNextWs = WorkspaceEngine.upsertWorkspaceFile(
            ws,
            generated.path,
            generated.dataUri,
        )
        val durationFrames = kotlin.math.ceil(generated.durationSec * fps).toInt().coerceAtLeast(15)
        var captionsPath: String? = null
        if (generated.captions.isNotEmpty() && generateCaptionsTs) {
            val capPath = "src/remotion/captions.ts"
            val capTs = RemotionAudioGenerator.buildCaptionsTsFile(
                cues = generated.captions,
                fps = fps,
                audioPath = generated.staticFileArg,
                durationFrames = durationFrames,
            )
            rawNextWs = WorkspaceEngine.upsertWorkspaceFile(rawNextWs, capPath, capTs)
            captionsPath = capPath
        } else if (kind !in setOf("sfx", "voiceover", "tts", "narration")) {
            val existingTypes = rawNextWs.files["src/remotion/types.ts"]?.content
            if (existingTypes != null) {
                val updatedTypes = RemotionAudioGenerator.updateBgmPathInTypesTs(
                    typesTsContent = existingTypes,
                    bgmStaticFileArg = generated.staticFileArg,
                )
                if (updatedTypes != existingTypes) {
                    rawNextWs = WorkspaceEngine.upsertWorkspaceFile(
                        rawNextWs,
                        "src/remotion/types.ts",
                        updatedTypes,
                    )
                }
            }
        }
        var (syncedWs, vmWarn) = if (ctx.deferVmSync) {
            rawNextWs to null
        } else {
            syncWorkspaceWriteThroughToVm(
                runtime = ctx.runtime,
                ws = rawNextWs,
                settings = settings,
                onStatus = ctx.onStatus,
            )
        }
        var finalCaptions = generated.captions
        val targetCaptionsPath = captionsPath
        var captionAlignment = if (targetCaptionsPath != null) "pcm-phrase-aligned" else null
        val activeSandboxId = syncedWs.daytonaSandboxId
        if (!ctx.deferVmSync && targetCaptionsPath != null && voiceoverScriptText.isNotBlank() &&
            settings.daytonaApiKey.isNotBlank() && !activeSandboxId.isNullOrBlank()
        ) {
            val home = ctx.runtime.daytonaClient.resolveSandboxHomeDir(
                sandboxId = activeSandboxId,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).getOrNull()
            if (!home.isNullOrBlank()) {
                ctx.onStatus("Menyelaraskan timing kata voiceover dengan audio asli (faster-whisper)…")
                val remoteWavPath = "$home/adam-app/${generated.path}"
                val alignRes = ctx.runtime.daytonaClient.transcribeVideoWithWhisperInSandbox(
                    sandboxId = activeSandboxId,
                    remotePath = remoteWavPath,
                    modelName = "small",
                    language = null,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                alignRes.onSuccess { tr ->
                    if (tr.words.isNotEmpty()) {
                        val whisperCues = tr.words.map { w ->
                            val sMs = (w.startSec * 1000.0).toLong().coerceAtLeast(0L)
                            val eMs = kotlin.math.max(sMs + 25L, (w.endSec * 1000.0).toLong())
                            RemotionCaptionCue(text = w.text, startMs = sMs, endMs = eMs)
                        }
                        val totalMs = kotlin.math.max(500L, (generated.durationSec * 1000.0).toLong())
                        val aligned = RemotionAudioGenerator.alignScriptToWhisperWords(
                            scriptText = voiceoverScriptText,
                            whisperWords = whisperCues,
                            totalMs = totalMs,
                        )
                        if (aligned.isNotEmpty()) {
                            finalCaptions = aligned
                            captionAlignment = "whisper-aligned"
                            val alignedCapTs = RemotionAudioGenerator.buildCaptionsTsFile(
                                cues = aligned,
                                fps = fps,
                                audioPath = generated.staticFileArg,
                                durationFrames = durationFrames,
                            )
                            val updatedCapWs = WorkspaceEngine.upsertWorkspaceFile(syncedWs, targetCaptionsPath, alignedCapTs)
                            val (reSynced, reWarn) = syncWorkspaceWriteThroughToVm(
                                runtime = ctx.runtime,
                                ws = updatedCapWs,
                                settings = settings,
                                onStatus = ctx.onStatus,
                            )
                            syncedWs = reSynced
                            if (reWarn != null) vmWarn = reWarn
                        }
                    }
                }
            }
        }
        ctx.onWorkspaceUpdate(syncedWs)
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
            .put("vmSynced", if (ctx.deferVmSync) false else syncedWs.vmBacked)
            .put("summary", "Generated $kind audio at ${generated.path} (${String.format(Locale.US, "%.1fs", generated.durationSec)})")
        if (targetCaptionsPath != null) {
            out.put("captionsPath", targetCaptionsPath)
            out.put("captionWordCount", finalCaptions.size)
            if (captionAlignment != null) out.put("captionAlignment", captionAlignment)
        }
        if (ctx.deferVmSync) out.put("vmSyncDeferred", true)
        if (vmWarn != null) out.put("vmSyncWarning", vmWarn)
        return AgentToolResult(true, out)
    }
}
