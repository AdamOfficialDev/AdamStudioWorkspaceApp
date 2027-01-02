package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.probeVideoInSandbox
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

    override fun declaration(caps: HarnessCapabilities): JSONObject {
        val bgmList = RemotionAudioGenerator.SUPPORTED_BGM_STYLES
        val sfxList = RemotionAudioGenerator.SUPPORTED_SFX_STYLES
        val ambList = RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES
        val styleEnum = org.json.JSONArray(bgmList + sfxList + ambList).toString()
        val styleDesc = "Untuk kind='bgm': ${bgmList.joinToString("|")}. Untuk kind='sfx': ${sfxList.joinToString("|")}. Untuk kind='ambience': ${ambList.joinToString("|")}."
        return toolDecl(
            "generate_remotion_audio",
            "Buat file audio stereo siap-pakai untuk video Remotion (`bgm` musik latar ritmis stereo, `sfx` efek suara komedi/berita/transisi/mekanik/dramatis, `ambience` room tone/hujan/mesin, atau `voiceover` narasi Gemini TTS dengan kontrol gaya bicara `deliveryStyle` + timing captions otomatis di `src/remotion/captions.ts`) dan simpan langsung ke `public/audio/` serta sinkronkan ke VM sebagai biner audio asli untuk `<Audio src={staticFile(...)} />`.",
            """{"type":"OBJECT","properties":{"kind":{"type":"STRING","enum":["bgm","sfx","ambience","voiceover"],"description":"Jenis audio: 'bgm' (musik latar stereo loop), 'sfx' (efek suara singkat), 'ambience' (layer room tone/hujan/mesin), atau 'voiceover' (narasi suara AI TTS + subtitle timing)."},"style":{"type":"STRING","enum":$styleEnum,"description":"$styleDesc"},"text":{"type":"STRING","description":"Wajib jika kind='voiceover': naskah narasi voiceover yang akan diucapkan oleh Gemini TTS. Tag inline seperti <short pause>, <long pause>, <laugh>, <sigh>, <breath> boleh dipakai dan otomatis dibersihkan dari teks captions."},"deliveryStyle":{"type":"STRING","description":"Opsional khusus kind='voiceover': instruksi gaya bicara/pembawaan berkelanjutan lewat speechMetadata.style (mis. 'gaya gaul Indonesia santai, akrab, ekspresif, tempo conversational cepat' atau 'formal news anchor, tegas, tenang')."},"speechRate":{"type":"NUMBER","description":"Opsional khusus kind='voiceover': pengali tempo bicara (0.65-1.6, default normal ~1.0)."},"voiceName":{"type":"STRING","enum":["Kore","Puck","Charon","Fenrir","Aoede","Zephyr"],"description":"Karakter suara Gemini TTS untuk voiceover (default 'Kore')."},"durationSec":{"type":"NUMBER","description":"Durasi target detik untuk bgm/ambience/sfx (bgm 2-32 detik, default 16.0; ambience 2-30 detik, default 12.0; sfx 0.14-1.6 detik)."},"targetPath":{"type":"STRING","description":"Opsional: path tujuan di workspace, mis. 'public/audio/bgm-custom.wav', 'public/audio/amb-studio.wav', atau 'public/audio/vo-intro.wav'."},"generateCaptionsTs":{"type":"BOOLEAN","description":"Default true untuk voiceover: otomatis buat/update 'src/remotion/captions.ts' berisi timing kata & frame."},"fps":{"type":"INTEGER","description":"FPS target untuk kalkulasi frame captions (default 30)."}},"required":["kind"]}""",
        )
    }

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean {
        val kind = args.optString("kind", "bgm").trim().lowercase()
        return kind !in setOf("voiceover", "tts", "narration")
    }

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val kind = args.optString("kind", "bgm").ifBlank { "bgm" }
        val style = args.optString("style", "").ifBlank { kind }
        val target = WorkspaceEngine.normalizeWorkspacePath(args.optString("targetPath")).ifBlank { "public/audio/$kind-$style.wav" }
        return "$kind: $target"
    }

    private fun resolveAudioExtension(mimeType: String): String {
        val lower = mimeType.trim().lowercase()
        return when {
            lower.contains("mpeg") || lower.contains("mp3") -> "mp3"
            lower.contains("ogg") || lower.contains("opus") -> "ogg"
            lower.contains("mp4") || lower.contains("aac") || lower.contains("m4a") -> "m4a"
            lower.contains("webm") -> "webm"
            else -> "wav"
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val settings = ctx.settings
        val kind = args.optString("kind", "bgm").trim().lowercase().ifBlank { "bgm" }
        val isVoiceover = kind in setOf("voiceover", "tts", "narration")
        val defaultStyle = when (kind) {
            "sfx" -> "whoosh"
            "ambience", "room-tone", "ambient" -> "studio-air"
            "voiceover", "tts", "narration" -> "narration"
            else -> "tech-pulse"
        }
        val style = args.optString("style", defaultStyle).trim().lowercase().ifBlank { defaultStyle }
        val deliveryStyle = if (isVoiceover) args.optString("deliveryStyle", "").trim().takeIf { it.isNotBlank() } else null
        val speechRate = if (isVoiceover && args.has("speechRate") && !args.isNull("speechRate")) {
            args.optDouble("speechRate").takeIf { it.isFinite() }?.coerceIn(0.65, 1.6)
        } else {
            null
        }
        val rawTarget = args.optString("targetPath", "").trim().takeIf { it.isNotBlank() }
        val durationSec = args.optDouble(
            "durationSec",
            when (kind) {
                "sfx" -> 0.55
                "ambience", "room-tone", "ambient" -> 12.0
                else -> RemotionAudioGenerator.DEFAULT_BGM_DURATION_SEC
            },
        )
        val fps = args.optInt("fps", 30).coerceIn(15, 60)
        val generateCaptionsTs = args.optBoolean("generateCaptionsTs", isVoiceover)

        val rawVoiceoverScriptText = if (isVoiceover) args.optString("text", "").trim() else ""
        val cleanVoiceoverCaptionText = if (isVoiceover) {
            RemotionAudioGenerator.stripInlineTtsTags(rawVoiceoverScriptText)
        } else {
            ""
        }
        val generated = when (kind) {
            "voiceover", "tts", "narration" -> {
                if (rawVoiceoverScriptText.isBlank()) {
                    return AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", "Parameter 'text' wajib diisi untuk kind='voiceover'.")
                            .put("summary", "Naskah voiceover kosong"),
                    )
                }
                val voiceName = args.optString("voiceName", "Kore").trim().ifBlank { "Kore" }
                ctx.onStatus(
                    if (deliveryStyle != null) "Menghasilkan voiceover AI ($voiceName • $deliveryStyle)…"
                    else "Menghasilkan voiceover AI ($voiceName)…",
                )
                val ttsRes = if (settings.apiKey.isNotBlank() && !settings.demoMode) {
                    SingleTurnAiService.generateVoiceoverWav(
                        runtime = ctx.runtime,
                        scriptText = rawVoiceoverScriptText,
                        voiceName = voiceName,
                        rawApiKeys = settings.apiKey,
                        geminiBaseUrl = settings.geminiBaseUrl,
                        preferredTtsModel = settings.ttsModelId.ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID },
                        deliveryStyle = deliveryStyle,
                        speechRate = speechRate,
                    )
                } else {
                    Result.failure(IllegalStateException("Gemini API key kosong atau mode demo."))
                }
                var usedSource = "gemini-tts:$voiceName"
                val (audioBytes, audioMime) = if (ttsRes.isSuccess) {
                    ttsRes.getOrThrow()
                } else {
                    val offlineBytes = ctx.offlineTtsFallback
                        ?.invoke(cleanVoiceoverCaptionText.ifBlank { rawVoiceoverScriptText })
                        ?.takeIf { it.size > 44 }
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
                val ext = resolveAudioExtension(audioMime)
                val path = RemotionAudioGenerator.normalizeAudioPath(
                    rawPath = rawTarget,
                    kind = "voiceover",
                    styleOrName = voiceName,
                    ext = ext,
                )
                val estDuration = RemotionAudioGenerator.estimateWavDurationSec(
                    wavBytes = audioBytes,
                    fallbackRate = 24_000,
                )
                val cues = if (estDuration > 0.0 && cleanVoiceoverCaptionText.isNotBlank()) {
                    RemotionAudioGenerator.buildWordCaptionCues(
                        text = cleanVoiceoverCaptionText,
                        durationSec = estDuration,
                        wavBytes = audioBytes,
                    )
                } else {
                    emptyList()
                }
                GeneratedRemotionAudio(
                    path = path,
                    publicUrl = "/" + path.removePrefix("public/"),
                    staticFileArg = RemotionAudioGenerator.toStaticFileArg(path),
                    mimeType = audioMime.ifBlank { "audio/wav" },
                    wavBytes = audioBytes,
                    dataUri = RemotionAudioGenerator.buildAudioDataUri(audioBytes, audioMime.ifBlank { "audio/wav" }),
                    durationSec = estDuration,
                    sampleRate = 24_000,
                    source = usedSource,
                    captions = cues,
                )
            }
            "sfx" -> {
                ctx.onStatus("Mensintesis efek suara SFX stereo ($style)…")
                RemotionAudioGenerator.generateSfxTrack(
                    style = style,
                    targetPath = rawTarget,
                )
            }
            "ambience", "room-tone", "ambient" -> {
                ctx.onStatus("Mensintesis layer ambience stereo ($style)…")
                RemotionAudioGenerator.generateAmbienceTrack(
                    style = style,
                    durationSec = durationSec,
                    targetPath = rawTarget,
                    sampleRate = RemotionAudioGenerator.DEFAULT_SAMPLE_RATE,
                )
            }
            else -> {
                ctx.onStatus("Mensintesis musik latar BGM stereo ($style)…")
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
        var actualDurationSec = generated.durationSec
        var durationFrames = if (actualDurationSec > 0.0) {
            kotlin.math.ceil(actualDurationSec * fps).toInt().coerceAtLeast(15)
        } else {
            0
        }
        var finalCaptions = generated.captions
        val targetCaptionsPath = if (isVoiceover && generateCaptionsTs && cleanVoiceoverCaptionText.isNotBlank()) {
            "src/remotion/captions.ts"
        } else {
            null
        }
        if (targetCaptionsPath != null && finalCaptions.isNotEmpty()) {
            val capTs = RemotionAudioGenerator.buildCaptionsTsFile(
                cues = finalCaptions,
                fps = fps,
                audioPath = generated.staticFileArg,
                durationFrames = durationFrames,
            )
            rawNextWs = WorkspaceEngine.upsertWorkspaceFile(rawNextWs, targetCaptionsPath, capTs)
        } else if (!isVoiceover && kind != "sfx") {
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
        var captionAlignment: String? = if (targetCaptionsPath != null && finalCaptions.isNotEmpty()) {
            "pcm-phrase-aligned"
        } else {
            null
        }
        var captionAlignmentWarning: String? = null
        var durationWarning: String? = if (isVoiceover && actualDurationSec <= 0.0) {
            "Durasi audio non-PCM (${generated.mimeType}) tidak bisa dihitung lokal; menunggu probe ffprobe/Whisper sandbox."
        } else {
            null
        }

        val activeSandboxId = syncedWs.daytonaSandboxId
        val canUseSandboxAudio = isVoiceover && !ctx.deferVmSync && settings.daytonaApiKey.isNotBlank() && !activeSandboxId.isNullOrBlank()
        if (canUseSandboxAudio) {
            val homeRes = ctx.runtime.daytonaClient.resolveSandboxHomeDir(
                sandboxId = activeSandboxId,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val home = homeRes.getOrNull()
            if (home.isNullOrBlank()) {
                val reason = homeRes.exceptionOrNull()?.message ?: "home directory sandbox tidak ditemukan"
                if (targetCaptionsPath != null) {
                    captionAlignmentWarning = "Alignment faster-whisper dilewati ($reason); menggunakan estimasi PCM lokal."
                }
            } else {
                val remoteAudioPath = "$home/adam-app/${generated.path}"
                if (actualDurationSec <= 0.0) {
                    ctx.onStatus("Mengukur durasi asli audio non-PCM (ffprobe)…")
                    val probeRes = ctx.runtime.daytonaClient.probeVideoInSandbox(
                        sandboxId = activeSandboxId,
                        remotePath = remoteAudioPath,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    probeRes.onSuccess { probe ->
                        if (probe.durationSec > 0.0) {
                            actualDurationSec = probe.durationSec
                            durationFrames = kotlin.math.ceil(actualDurationSec * fps).toInt().coerceAtLeast(15)
                            durationWarning = null
                            if (targetCaptionsPath != null && finalCaptions.isEmpty()) {
                                finalCaptions = RemotionAudioGenerator.buildWordCaptionCues(
                                    text = cleanVoiceoverCaptionText,
                                    durationSec = actualDurationSec,
                                    wavBytes = generated.wavBytes,
                                )
                                captionAlignment = "estimated-duration"
                            }
                        }
                    }.onFailure { err ->
                        durationWarning = "Probe durasi audio non-PCM gagal: ${err.message ?: "ffprobe error"}"
                    }
                }
                if (targetCaptionsPath != null) {
                    ctx.onStatus("Menyelaraskan timing kata voiceover dengan audio asli (faster-whisper)…")
                    val alignRes = ctx.runtime.daytonaClient.transcribeVideoWithWhisperInSandbox(
                        sandboxId = activeSandboxId,
                        remotePath = remoteAudioPath,
                        modelName = "small",
                        language = null,
                        initialPrompt = cleanVoiceoverCaptionText.take(220).ifBlank { null },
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
                            if (actualDurationSec <= 0.0) {
                                val derivedDur = kotlin.math.max(tr.durationSec, tr.words.last().endSec)
                                if (derivedDur > 0.0) {
                                    actualDurationSec = derivedDur
                                    durationFrames = kotlin.math.ceil(actualDurationSec * fps).toInt().coerceAtLeast(15)
                                    durationWarning = null
                                }
                            }
                            val totalMs = kotlin.math.max(
                                500L,
                                if (actualDurationSec > 0.0) (actualDurationSec * 1000.0).toLong() else whisperCues.last().endMs,
                            )
                            val aligned = RemotionAudioGenerator.alignScriptToWhisperWords(
                                scriptText = cleanVoiceoverCaptionText,
                                whisperWords = whisperCues,
                                totalMs = totalMs,
                            )
                            if (aligned.isNotEmpty()) {
                                finalCaptions = aligned
                                captionAlignment = "whisper-aligned"
                                captionAlignmentWarning = null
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
                            } else {
                                captionAlignmentWarning = "Hasil alignment Whisper kosong; memakai fallback ${captionAlignment ?: "lokal"}."
                            }
                        } else {
                            captionAlignmentWarning = "faster-whisper tidak mendeteksi kata pada audio; memakai fallback ${captionAlignment ?: "lokal"}."
                        }
                    }.onFailure { err ->
                        captionAlignmentWarning = "Alignment faster-whisper gagal (${err.message ?: "error tidak diketahui"}); memakai fallback ${captionAlignment ?: "lokal"}."
                    }
                    // If ffprobe recovered duration on a non-PCM file but Whisper didn't write captions.ts, persist the fallback captions now.
                    if (captionAlignment != "whisper-aligned" && finalCaptions.isNotEmpty() && !syncedWs.files.containsKey(targetCaptionsPath)) {
                        val fallbackCapTs = RemotionAudioGenerator.buildCaptionsTsFile(
                            cues = finalCaptions,
                            fps = fps,
                            audioPath = generated.staticFileArg,
                            durationFrames = durationFrames,
                        )
                        val updatedCapWs = WorkspaceEngine.upsertWorkspaceFile(syncedWs, targetCaptionsPath, fallbackCapTs)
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
        } else if (targetCaptionsPath != null) {
            captionAlignmentWarning = when {
                ctx.deferVmSync -> "Alignment faster-whisper dilewati karena sync VM ditunda."
                settings.daytonaApiKey.isBlank() || activeSandboxId.isNullOrBlank() -> "Sandbox Daytona belum aktif; captions memakai fallback ${captionAlignment ?: "lokal"} (belum di-align faster-whisper)."
                else -> null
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
            .put("durationSec", kotlin.math.round(actualDurationSec * 100.0) / 100.0)
            .put("durationFrames", durationFrames)
            .put("source", generated.source)
            .put("vmSynced", if (ctx.deferVmSync) false else syncedWs.vmBacked)
            .put(
                "summary",
                if (actualDurationSec > 0.0) {
                    "Generated $kind audio at ${generated.path} (${String.format(Locale.US, "%.1fs", actualDurationSec)})"
                } else {
                    "Generated $kind audio at ${generated.path} (duration unknown)"
                },
            )
        if (deliveryStyle != null) out.put("deliveryStyle", deliveryStyle)
        if (speechRate != null) out.put("speechRate", speechRate)
        if (targetCaptionsPath != null) {
            out.put("captionsPath", targetCaptionsPath)
            out.put("captionWordCount", finalCaptions.size)
            if (captionAlignment != null) out.put("captionAlignment", captionAlignment)
            if (captionAlignmentWarning != null) out.put("captionAlignmentWarning", captionAlignmentWarning)
        }
        if (durationWarning != null) out.put("durationWarning", durationWarning)
        if (ctx.deferVmSync) out.put("vmSyncDeferred", true)
        if (vmWarn != null) out.put("vmSyncWarning", vmWarn)
        return AgentToolResult(true, out)
    }
}
