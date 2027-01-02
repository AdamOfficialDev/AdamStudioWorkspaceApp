package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.ALLOWED_WHISPER_MODELS
import com.adamstudio.workspace.data.remote.ClipSegmentSpec
import com.adamstudio.workspace.data.remote.DAYTONA_RAW_MEDIA_DIR_NAME
import com.adamstudio.workspace.data.remote.DAYTONA_RAW_MEDIA_MAX_BYTES
import com.adamstudio.workspace.data.remote.WHISPER_LOW_CONFIDENCE_THRESHOLD
import com.adamstudio.workspace.data.remote.checkRemoteFileSize
import com.adamstudio.workspace.data.remote.computeNonSilentSegments
import com.adamstudio.workspace.data.remote.FaceBox
import com.adamstudio.workspace.data.remote.analyzeAudioBeatsInSandbox
import com.adamstudio.workspace.data.remote.cutAndNormalizeClipInSandbox
import com.adamstudio.workspace.data.remote.detectScenesInSandbox
import com.adamstudio.workspace.data.remote.exportGifInSandbox
import com.adamstudio.workspace.data.remote.extractFramesInSandbox
import com.adamstudio.workspace.data.remote.extractSpeechMp3Base64InSandbox
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.inferMediaExtensionFromMime
import com.adamstudio.workspace.data.remote.isolateSubjectInSandbox
import com.adamstudio.workspace.data.remote.listVmMediaInSandbox
import com.adamstudio.workspace.data.remote.precompositeGridInSandbox
import com.adamstudio.workspace.data.remote.probeVideoInSandbox
import com.adamstudio.workspace.data.remote.resolveSandboxHomeDir
import com.adamstudio.workspace.data.remote.sanitizeAssetImagePrefix
import com.adamstudio.workspace.data.remote.sanitizeClipOutputName
import com.adamstudio.workspace.data.remote.sanitizeGifOutputName
import com.adamstudio.workspace.data.remote.sanitizeMaskOutputName
import com.adamstudio.workspace.data.remote.sanitizeRawMediaFileName
import com.adamstudio.workspace.data.remote.stabilizeClipInSandbox
import com.adamstudio.workspace.data.remote.trackFacesInSandbox
import com.adamstudio.workspace.data.remote.transcribeVideoWithWhisperInSandbox
import com.adamstudio.workspace.data.remote.uploadBytesStreaming
import com.adamstudio.workspace.data.remote.uploadFileStreaming
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionCaptionCue
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.syncWorkspaceWriteThroughToVm
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.isLockedReanimateShellPath
import com.adamstudio.workspace.harness.core.toolDecl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToLong

private const val MAX_RETURNED_WHISPER_WORDS = 1500

internal object SandboxVideoClipperTool : HarnessTool {
    override val name: String = "sandbox_video_clipper"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent || !caps.daytonaActive) return false
        val ws = caps.workspace
        return caps.isReanimate || (ws != null && hasRemotionProjectManifest(ws.files, ws.vmFileTree))
    }

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean {
        val act = args.optString("action", "").trim().lowercase(Locale.US)
        return act == "list_attachments" || act == "list_vm_media"
    }

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean {
        val act = args.optString("action", "").trim().lowercase(Locale.US)
        return act == "list_attachments" ||
            act == "list_vm_media" ||
            act == "probe" ||
            act == "detect_scenes" ||
            act == "track_faces" ||
            act == "analyze_audio_beats"
    }

    override fun isParallelizable(toolName: String, args: JSONObject): Boolean {
        val act = args.optString("action", "").trim().lowercase(Locale.US)
        return act == "list_attachments" || act == "list_vm_media"
    }

    override fun isMutating(toolName: String, args: JSONObject): Boolean {
        val act = args.optString("action", "").trim().lowercase(Locale.US)
        return act == "upload_attachment" ||
            act == "cut_clip" ||
            act == "precomposite_grid" ||
            act == "isolate_subject" ||
            act == "extract_frame" ||
            act == "export_gif" ||
            act == "stabilize_clip" ||
            (act == "transcribe" && args.optBoolean("writeCaptionsTs", false))
    }

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = false

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val act = args.optString("action", "list_attachments").trim().lowercase(Locale.US)
        return when (act) {
            "upload_attachment" -> "upload ${args.optString("attachmentId").ifBlank { "video" }}"
            "probe" -> "probe ${args.optString("remotePath").substringAfterLast('/')}"
            "detect_scenes" -> "scenes ${args.optString("remotePath").substringAfterLast('/')}"
            "track_faces" -> "faces ${args.optString("remotePath").substringAfterLast('/')}"
            "analyze_audio_beats" -> "beats ${args.optString("remotePath").substringAfterLast('/')}"
            "transcribe" -> "transcribe (${args.optString("model", "small")})"
            "cut_clip" -> "cut ${args.optString("outputName", "clip_01.mp4")}"
            "precomposite_grid" -> "grid ${args.optString("outputName", "clip_grid.mp4")}"
            "isolate_subject" -> "mask ${args.optString("outputName", "clip_fg_mask.webm")}"
            "extract_frame" -> "frame ${args.optString("outputName", "frame")}"
            "export_gif" -> "gif ${args.optString("outputName", "clip_loop.gif")}"
            "stabilize_clip" -> "stabilize ${args.optString("outputName", "clip_stab.mp4")}"
            else -> act
        }
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject {
        val audioFxEnum = JSONArray(RemotionLutCatalog.SUPPORTED_AUDIO_FX_PRESETS).toString()
        val videoFxEnum = JSONArray(RemotionLutCatalog.SUPPORTED_VIDEO_FILTER_PRESETS).toString()
        val lookEnum = JSONArray(RemotionLutCatalog.SUPPORTED_LOOK_PRESETS).toString()
        val lutEnum = JSONArray(RemotionLutCatalog.SUPPORTED_LUT_IDS).toString()
        return toolDecl(
            "sandbox_video_clipper",
            "Bridge video mentah (streaming multipart upload hingga 200 MB ke \$HOME/.adam-media di Daytona VM) & mesin clipper FFmpeg Pro + faster-whisper + PySceneDetect + MediaPipe: probe, detect_scenes, track_faces, analyze_audio_beats, transcribe, cut_clip (24 LUT 3D, 20 filter, 16 look, 16 audio FX, transformasi flip/rotate/vignette/denoise/fade/reverse/blurBackdropFill), precomposite_grid, isolate_subject, extract_frame, export_gif, dan stabilize_clip.",
            """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["list_attachments","upload_attachment","list_vm_media","probe","detect_scenes","track_faces","analyze_audio_beats","transcribe","cut_clip","precomposite_grid","isolate_subject","extract_frame","export_gif","stabilize_clip"],"description":"Aksi clipper yang dijalankan. Gunakan extract_frame untuk snapshot JPG/PNG B-roll, export_gif untuk GIF loop palettegen, stabilize_clip untuk stabilisasi kamera deshake, analyze_audio_beats untuk BPM/beat markers, dan isolate_subject untuk cutout VP9 alpha."},"attachmentId":{"type":"STRING","description":"Untuk upload_attachment: ID lampiran video dari pesan user (otomatis jika hanya ada 1 video)."},"remotePath":{"type":"STRING","description":"Path absolut di ${'$'}HOME/.adam-media/... atau relatif .adam-media/... / public/clips/..."},"genreProfile":{"type":"STRING","enum":["education","meme","podcast","cinematic"],"description":"Opsional untuk probe/cut_clip: menentukan ambang silence default (meme=0.20s, podcast=0.35s, education=0.45s, cinematic=0.90s)."},"noiseDb":{"type":"NUMBER","description":"Untuk probe: ambang kebisingan silencedetect dB (default -32)."},"minSilenceSec":{"type":"NUMBER","description":"Untuk probe: durasi hening minimal detik (override genreProfile)."},"paddingSec":{"type":"NUMBER","description":"Padding lembut di sekitar potongan hening (default 0.08 detik)."},"threshold":{"type":"NUMBER","description":"Untuk detect_scenes: ambang ContentDetector PySceneDetect 5-90 (default 27). Untuk isolate_subject: ambang mask segmentasi 0.15-0.85 (default 0.5)."},"minSceneLenSec":{"type":"NUMBER","description":"Untuk detect_scenes: durasi adegan minimal detik (default 0.6)."},"sampleFps":{"type":"NUMBER","description":"Untuk track_faces: laju sampling MediaPipe 1-10 fps (default 3.0)."},"minConfidence":{"type":"NUMBER","description":"Untuk track_faces: ambang kepercayaan wajah 0.15-0.95 (default 0.5)."},"emaAlpha":{"type":"NUMBER","description":"Untuk track_faces: faktor EMA smoothing 0.05-1.0 (default 0.24)."},"deadzoneX":{"type":"NUMBER","description":"Untuk track_faces: deadzone horizontal 0-0.25 agar kamera tidak goyang (default 0.045)."},"deadzoneY":{"type":"NUMBER","description":"Untuk track_faces: deadzone vertikal 0-0.25 (default 0.06)."},"sceneCutTimesSec":{"type":"ARRAY","items":{"type":"NUMBER"},"description":"Untuk track_faces: daftar detik potongan adegan (dari detect_scenes) agar perpindahan kamera snap tajam antar pembicara."},"model":{"type":"STRING","enum":["tiny","base","small","medium","large-v3-turbo"],"description":"Untuk transcribe: model faster-whisper CPU int8 (default 'small'; gunakan 'medium' atau 'large-v3-turbo' untuk akurasi maksimal podcast Indonesia/bising)."},"language":{"type":"STRING","description":"Opsional kode bahasa ISO (mis. 'id', 'en')."},"initialPrompt":{"type":"STRING","description":"Opsional konteks/petunjuk kosakata untuk transcribe (nama host/tamu, istilah khusus/brand)."},"proofreadWithAi":{"type":"BOOLEAN","description":"Untuk transcribe: otomatis dengarkan audio MP3 asli via Gemini untuk koreksi ejaan & tanda baca sambil menjaga timestamp Whisper (default true)."},"censorProfanity":{"type":"BOOLEAN","description":"Untuk transcribe (default true): sensor kontekstual kata kasar 1-2 huruf tengah dengan '*'."},"startSec":{"type":"NUMBER","description":"Awal rentang detik (detect_scenes/track_faces/analyze_audio_beats/transcribe/cut_clip/precomposite_grid/isolate_subject/extract_frame/export_gif)."},"endSec":{"type":"NUMBER","description":"Akhir rentang detik (detect_scenes/track_faces/analyze_audio_beats/transcribe/cut_clip/precomposite_grid/isolate_subject/export_gif)."},"timesSec":{"type":"ARRAY","items":{"type":"NUMBER"},"description":"Untuk extract_frame: daftar detik snapshot (maks 24 frame) ke public/assets/<outputName>_XX.<fmt>."},"imageFormat":{"type":"STRING","enum":["jpg","png"],"description":"Untuk extract_frame: format gambar output (default 'jpg')."},"gifWidth":{"type":"INTEGER","description":"Untuk export_gif: lebar GIF 160-1280px (default 480)."},"gifFps":{"type":"INTEGER","description":"Untuk export_gif: frame rate GIF 5-25fps (default 12)."},"maxBeats":{"type":"INTEGER","description":"Untuk analyze_audio_beats: batas maksimal beat markers (default 180)."},"maxPeaks":{"type":"INTEGER","description":"Untuk analyze_audio_beats: batas maksimal puncak energi RMS (default 40)."},"writeCaptionsTs":{"type":"BOOLEAN","description":"Untuk transcribe: tulis hasil timestamp ke src/remotion/captions.ts (audioPath='')."},"shiftByStartSec":{"type":"BOOLEAN","description":"Untuk transcribe: geser timestamp mundur sebesar startSec agar mulai dari 0."},"targetCaptionsPath":{"type":"STRING","description":"Opsional path tujuan captions TS di bawah src/remotion/ (default 'src/remotion/captions.ts')."},"outputName":{"type":"STRING","description":"Nama file output di public/clips/ (atau prefix di public/assets/ untuk extract_frame)."},"segments":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"startSec":{"type":"NUMBER"},"endSec":{"type":"NUMBER"}},"required":["startSec","endSec"]},"description":"Untuk cut_clip: daftar segmen [startSec, endSec] yang digabung (jump-cut)."},"faces":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"x":{"type":"NUMBER"},"y":{"type":"NUMBER"},"w":{"type":"NUMBER"},"h":{"type":"NUMBER"}},"required":["x","y","w","h"]},"description":"Untuk precomposite_grid: 2-3 bounding box wajah ternormalisasi (0..1) dari track_faces."},"layout":{"type":"STRING","enum":["grid-2","grid-3"],"description":"Untuk precomposite_grid: mode split-screen grid (default 'grid-3' bila >= 3 wajah)."},"targetWidth":{"type":"INTEGER","description":"Lebar target untuk precomposite_grid atau cut_clip(blurBackdropFill=true) (default 1080)."},"targetHeight":{"type":"INTEGER","description":"Tinggi target untuk precomposite_grid atau cut_clip(blurBackdropFill=true) (default 1920)."},"trimSilences":{"type":"BOOLEAN","description":"Untuk cut_clip dengan startSec/endSec: otomatis buang jeda hening sebelum memotong."},"fps":{"type":"INTEGER","description":"Target frame rate CFR output (default 30)."},"normalizeLoudness":{"type":"BOOLEAN","description":"Normalisasi audio ke targetLufs via loudnorm (default true)."},"targetLufs":{"type":"NUMBER","description":"Target loudness LUFS (default -14)."},"makeProxy":{"type":"BOOLEAN","description":"Buat proxy preview ringan 480px di public/clips/<out>_proxy.mp4/.webm (default true)."},"maxWidth":{"type":"INTEGER","description":"Opsional batas lebar maksimum output video (320-3840; extract_frame 160-3840; isolate_subject maks 1920)."},"colorGrade":{"type":"OBJECT","properties":{"contrast":{"type":"NUMBER"},"saturate":{"type":"NUMBER"},"brightness":{"type":"NUMBER"}},"description":"Opsional untuk cut_clip: bake eq color grade langsung via FFmpeg."},"audioFx":{"type":"STRING","enum":$audioFxEnum,"description":"Opsional untuk cut_clip: 16 preset audio FX FFmpeg."},"videoFilterPreset":{"type":"STRING","enum":$videoFxEnum,"description":"Opsional untuk cut_clip: 20 preset filter visual FFmpeg CPU-safe."},"lookPreset":{"type":"STRING","enum":$lookEnum,"description":"Opsional untuk cut_clip: 16 preset finishing color look sinematik FFmpeg."},"lutPreset":{"type":"STRING","enum":$lutEnum,"description":"Opsional untuk cut_clip: 24 preset 3D LUT (.cube 17x17x17) built-in (lihat src/remotion/lutCatalog.ts)."},"lutIntensity":{"type":"NUMBER","description":"Opsional untuk cut_clip: kekuatan pencampuran lutPreset 0.0-1.0 (default 1.0)."},"lutPath":{"type":"STRING","description":"Opsional untuk cut_clip: path file 3D LUT .cube custom di dalam ~/adam-app atau ~/.adam-media (atau 'builtin:<id>')."},"voiceCleanup":{"type":"BOOLEAN","description":"Opsional untuk cut_clip: bersihkan vokal (afftdn + highpass 80Hz + compressor + de-harsh) sebelum loudnorm."},"speedFactor":{"type":"NUMBER","description":"Opsional untuk cut_clip: bake perubahan kecepatan video/audio 0.25-4.0 (setpts + chained atempo)."},"flipH":{"type":"BOOLEAN","description":"Opsional untuk cut_clip: mirror horizontal (hflip)."},"flipV":{"type":"BOOLEAN","description":"Opsional untuk cut_clip: balik vertikal (vflip)."},"rotateDeg":{"type":"INTEGER","description":"Opsional untuk cut_clip: rotasi video dalam derajat (nilai valid: 0, 90, 180, 270, atau -90) via transpose/flip."},"vignette":{"type":"NUMBER","description":"Opsional untuk cut_clip: intensitas vignette tepi gelap 0.0-1.0."},"denoiseVideo":{"type":"BOOLEAN","description":"Opsional untuk cut_clip: kurangi noise/grain kamera via FFmpeg hqdn3d."},"fadeInSec":{"type":"NUMBER","description":"Opsional untuk cut_clip: fade-in video & audio (detik, 0-10)."},"fadeOutSec":{"type":"NUMBER","description":"Opsional untuk cut_clip: fade-out video & audio (detik, 0-10)."},"reverse":{"type":"BOOLEAN","description":"Opsional untuk cut_clip: putar balik video & audio (reverse/areverse)."},"blurBackdropFill":{"type":"BOOLEAN","description":"Opsional untuk cut_clip: bake latar blur rasio penuh (mis. 16:9→9:16 tanpa bar hitam) menggunakan targetWidth/targetHeight (default 1080×1920)."}},"required":["action"]}""",
        )
    }

    override suspend fun execute(
        toolName: String,
        args: JSONObject,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val action = args.optString("action", "").trim().lowercase(Locale.US)
        if (action == "list_attachments") {
            return handleListAttachments(ctx)
        }
        val settings = ctx.settings
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("ok", false).put("error", "DAYTONA_API_KEY belum diisi."))
        }
        return when (action) {
            "upload_attachment" -> handleUploadAttachment(args, ctx)
            "list_vm_media" -> handleListVmMedia(ctx)
            "probe" -> handleProbe(args, ctx)
            "detect_scenes" -> handleDetectScenes(args, ctx)
            "track_faces" -> handleTrackFaces(args, ctx)
            "analyze_audio_beats" -> handleAnalyzeAudioBeats(args, ctx)
            "transcribe" -> handleTranscribe(args, ctx)
            "cut_clip" -> handleCutClip(args, ctx)
            "precomposite_grid" -> handlePrecompositeGrid(args, ctx)
            "isolate_subject" -> handleIsolateSubject(args, ctx)
            "extract_frame" -> handleExtractFrame(args, ctx)
            "export_gif" -> handleExportGif(args, ctx)
            "stabilize_clip" -> handleStabilizeClip(args, ctx)
            else -> AgentToolResult(
                false,
                JSONObject().put("ok", false).put("error", "Action sandbox_video_clipper tidak dikenal: $action"),
            )
        }
    }

    private fun handleListAttachments(ctx: HarnessToolContext): AgentToolResult {
        val arr = JSONArray()
        for (att in ctx.mediaAttachments) {
            val diskFile = att.previewUri?.takeIf { it.startsWith("/") }?.let(::File)
            val effectiveSize = when {
                diskFile != null && diskFile.exists() -> diskFile.length()
                att.size > 0L -> att.size
                else -> 0L
            }
            arr.put(
                JSONObject()
                    .put("attachmentId", att.id)
                    .put("name", att.name)
                    .put("mimeType", att.mimeType)
                    .put("sizeBytes", effectiveSize)
                    .put("sizeLabel", if (effectiveSize > 0L) StudioFormatUtils.formatBytes(effectiveSize) else "unknown")
                    .put("durationSec", att.durationSec ?: JSONObject.NULL)
                    .put("hasDiskFile", diskFile != null && diskFile.exists())
                    .put("hasInlineData", !att.data.isNullOrBlank())
                    .put("exceedsMaxLimit", effectiveSize > DAYTONA_RAW_MEDIA_MAX_BYTES),
            )
        }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "list_attachments")
                .put("count", arr.length())
                .put("maxUploadBytes", DAYTONA_RAW_MEDIA_MAX_BYTES)
                .put("attachments", arr)
                .put("summary", "${arr.length()} video mentah tersedia"),
        )
    }

    private suspend fun ensureSandbox(ctx: HarnessToolContext): Result<Pair<VirtualWorkspace, String>> {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val settings = ctx.settings
        val ensured = ctx.runtime.daytonaClient.ensureSandbox(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        return ensured.map { id ->
            val updated = if (ws.daytonaSandboxId != id) {
                ws.copy(daytonaSandboxId = id, vmBacked = true).also(ctx.onWorkspaceUpdate)
            } else {
                ws
            }
            updated to id
        }
    }

    private suspend fun handleUploadAttachment(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val requestedId = args.optString("attachmentId", "").trim()
        val att = when {
            requestedId.isNotBlank() -> ctx.mediaAttachments.firstOrNull { it.id == requestedId }
            ctx.mediaAttachments.size == 1 -> ctx.mediaAttachments.first()
            ctx.mediaAttachments.isEmpty() -> return err("Tidak ada lampiran video mentah di percakapan ini.")
            else -> return err("Ada ${ctx.mediaAttachments.size} video. Sertakan parameter 'attachmentId' yang spesifik.")
        } ?: return err("Lampiran video dengan attachmentId='$requestedId' tidak ditemukan.")

        val diskFile = att.previewUri
            ?.takeIf { it.startsWith("/") }
            ?.let(::File)
            ?.takeIf { it.exists() && it.isFile }

        val inlineBytes: ByteArray? = if (diskFile == null) {
            val b64 = att.data?.takeIf { it.isNotBlank() }
                ?: runCatching { StudioRepository.readAttachmentBase64(att) }.getOrNull()
            b64?.takeIf { it.isNotBlank() }?.let { raw ->
                runCatching { Base64.getMimeDecoder().decode(raw.replace(Regex("\\s+"), "")) }.getOrNull()
            }
        } else {
            null
        }

        if (diskFile == null && inlineBytes == null) {
            return err("Sumber file lokal untuk attachmentId='${att.id}' (${att.name}) tidak ditemukan di perangkat.")
        }
        val totalBytes = diskFile?.length() ?: inlineBytes!!.size.toLong()
        if (totalBytes <= 0L) {
            return err("File video '${att.name}' kosong (0 byte).")
        }
        if (totalBytes > DAYTONA_RAW_MEDIA_MAX_BYTES) {
            return err(
                "Ukuran video (${StudioFormatUtils.formatBytes(totalBytes)}) melebihi batas upload 200 MB.",
            )
        }

        val (_, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        val daytona = ctx.runtime.daytonaClient
        val settings = ctx.settings
        val home = daytona.resolveSandboxHomeDir(
            sandboxId = sandboxId,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).getOrElse { return err("Gagal membaca HOME sandbox: ${it.message}") }

        val ext = inferMediaExtensionFromMime(att.mimeType)
        val safeFile = sanitizeRawMediaFileName(att.name, att.id, ext)
        val remotePath = "$home/$DAYTONA_RAW_MEDIA_DIR_NAME/$safeFile"
        val mtime = diskFile?.lastModified() ?: 0L
        val cacheKey = "$sandboxId|${att.id}|$totalBytes|$mtime"

        val cached = daytona.uploadedRawMediaCache[cacheKey]
        if (cached == remotePath) {
            val remoteSize = daytona.checkRemoteFileSize(
                sandboxId = sandboxId,
                remotePath = remotePath,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (remoteSize == totalBytes) {
                return AgentToolResult(
                    true,
                    JSONObject()
                        .put("ok", true)
                        .put("action", "upload_attachment")
                        .put("attachmentId", att.id)
                        .put("sandboxId", sandboxId)
                        .put("remotePath", remotePath)
                        .put("fileName", safeFile)
                        .put("bytesUploaded", totalBytes)
                        .put("reusedCache", true)
                        .put("summary", "Video sudah ada di VM (${StudioFormatUtils.formatBytes(totalBytes)})"),
                )
            }
            daytona.uploadedRawMediaCache.remove(cacheKey)
        }

        ctx.onStatus("Mengunggah video mentah ke Daytona VM (${StudioFormatUtils.formatBytes(totalBytes)})…")
        val progressCb: (Long, Long) -> Unit = { written, total ->
            val pct = if (total > 0L) ((written * 100L) / total).coerceIn(0L, 100L) else 0L
            ctx.onStatus("Mengunggah $safeFile ($pct%)…")
        }
        val uploadRes = if (diskFile != null) {
            daytona.uploadFileStreaming(
                sandboxId = sandboxId,
                localFile = diskFile,
                remotePath = remotePath,
                mimeType = att.mimeType.ifBlank { "video/mp4" },
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
                onProgress = progressCb,
            )
        } else {
            daytona.uploadBytesStreaming(
                sandboxId = sandboxId,
                bytes = inlineBytes!!,
                remotePath = remotePath,
                mimeType = att.mimeType.ifBlank { "video/mp4" },
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
                onProgress = progressCb,
            )
        }.getOrElse { return err("Upload video gagal: ${it.message}") }

        daytona.uploadedRawMediaCache[cacheKey] = uploadRes.remotePath
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "upload_attachment")
                .put("attachmentId", att.id)
                .put("sandboxId", sandboxId)
                .put("remotePath", uploadRes.remotePath)
                .put("fileName", safeFile)
                .put("bytesUploaded", uploadRes.bytesUploaded)
                .put("reusedCache", false)
                .put("summary", "Terunggah: $safeFile (${StudioFormatUtils.formatBytes(uploadRes.bytesUploaded)})"),
        )
    }

    private suspend fun handleListVmMedia(ctx: HarnessToolContext): AgentToolResult {
        val (_, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        val settings = ctx.settings
        val items = ctx.runtime.daytonaClient.listVmMediaInSandbox(
            sandboxId = sandboxId,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).getOrElse { return err("Gagal membaca daftar media VM: ${it.message}") }
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("name", it.name)
                    .put("path", it.path)
                    .put("sizeBytes", it.sizeBytes)
                    .put("modifiedEpochSec", it.modifiedEpochSec)
                    .put("scope", it.scope),
            )
        }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "list_vm_media")
                .put("count", arr.length())
                .put("items", arr)
                .put("summary", "${arr.length()} file media di VM"),
        )
    }

    private fun defaultSilenceForGenre(genreProfile: String): Double = when (genreProfile.trim().lowercase(Locale.US)) {
        "meme" -> 0.20
        "podcast" -> 0.35
        "education" -> 0.45
        "cinematic" -> 0.90
        else -> 0.35
    }

    private suspend fun handleProbe(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val noiseDb = if (args.has("noiseDb") && !args.isNull("noiseDb")) args.optDouble("noiseDb", -32.0) else -32.0
        val genre = args.optString("genreProfile", "")
        val minSilenceSec = if (args.has("minSilenceSec") && !args.isNull("minSilenceSec")) {
            args.optDouble("minSilenceSec", defaultSilenceForGenre(genre))
        } else {
            defaultSilenceForGenre(genre)
        }
        val paddingSec = if (args.has("paddingSec") && !args.isNull("paddingSec")) args.optDouble("paddingSec", 0.08) else 0.08

        val (_, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Menganalisis metadata & jeda hening video…")
        val probe = ctx.runtime.daytonaClient.probeVideoInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            noiseDb = noiseDb,
            minSilenceSec = minSilenceSec,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse { return err("Probe video gagal: ${it.message}") }

        val nonSilent = computeNonSilentSegments(
            durationSec = probe.durationSec,
            silences = probe.silences,
            startSec = 0.0,
            endSec = probe.durationSec,
            paddingSec = paddingSec,
        )
        val silArr = JSONArray().apply {
            for (s in probe.silences) {
                put(JSONObject().put("startSec", s.startSec).put("endSec", s.endSec).put("durationSec", s.durationSec))
            }
        }
        val nonSilArr = JSONArray().apply {
            for (seg in nonSilent) {
                put(JSONObject().put("startSec", seg.startSec).put("endSec", seg.endSec))
            }
        }
        val aspectRec = resolveEffectiveVideoAspect(probe.width, probe.height, probe.rotation)
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "probe")
                .put("remotePath", probe.remotePath)
                .put("sizeBytes", probe.sizeBytes)
                .put("durationSec", probe.durationSec)
                .put("width", probe.width)
                .put("height", probe.height)
                .put("rotation", probe.rotation)
                .put("displayWidth", aspectRec.displayWidth)
                .put("displayHeight", aspectRec.displayHeight)
                .put("orientation", aspectRec.orientation)
                .put("suggestedAspect", aspectRec.suggestedAspect)
                .put("suggestedLayoutMode", aspectRec.suggestedLayoutMode)
                .put("videoCodec", probe.videoCodec)
                .put("audioCodec", probe.audioCodec ?: JSONObject.NULL)
                .put("hasAudio", probe.hasAudio)
                .put("avgFps", probe.avgFps)
                .put("rFps", probe.rFps)
                .put("isVfr", probe.isVfr)
                .put("minSilenceSecUsed", minSilenceSec)
                .put("silences", silArr)
                .put("silenceCount", silArr.length())
                .put("nonSilentSegments", nonSilArr)
                .put(
                    "summary",
                    "${aspectRec.displayWidth}x${aspectRec.displayHeight} (${aspectRec.suggestedAspect} ${aspectRec.orientation}) • ${probe.durationSec}s • ${probe.avgFps}fps${if (probe.isVfr) " (VFR)" else ""} • ${probe.silences.size} jeda",
                ),
        )
    }

    private suspend fun handleTranscribe(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val model = args.optString("model", "small").trim().lowercase(Locale.US).ifBlank { "small" }
        if (model !in ALLOWED_WHISPER_MODELS) {
            return err("Model Whisper '$model' tidak didukung. Pilih: tiny, base, small, medium, atau large-v3-turbo.")
        }
        val language = args.optString("language", "").trim().takeIf { it.isNotBlank() }
        val initialPrompt = args.optString("initialPrompt", "").trim().takeIf { it.isNotBlank() }
        val proofreadWithAi = args.optBoolean("proofreadWithAi", true)
        val censorProfanity = args.optBoolean("censorProfanity", true)
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec") else null
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec") else null
        val writeCaptionsTs = args.optBoolean("writeCaptionsTs", false)
        val shiftByStartSec = args.optBoolean("shiftByStartSec", false)
        val fps = args.optInt("fps", 30).coerceIn(15, 60)
        val rawCapPath = args.optString("targetCaptionsPath", "src/remotion/captions.ts")
            .trim().replace('\\', '/').trimStart('/').ifBlank { "src/remotion/captions.ts" }
        if (writeCaptionsTs) {
            if (!rawCapPath.startsWith("src/remotion/") || !rawCapPath.endsWith(".ts") ||
                rawCapPath.contains("..") || isLockedReanimateShellPath(rawCapPath)
            ) {
                return err("targetCaptionsPath harus berupa file .ts di dalam src/remotion/.")
            }
        }

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Mentranskripsi audio dengan faster-whisper ($model) + pembersihan vokal…")
        val res = ctx.runtime.daytonaClient.transcribeVideoWithWhisperInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            modelName = model,
            language = language,
            startSec = startSec,
            endSec = endSec,
            initialPrompt = initialPrompt,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse {
            return err("Transkripsi Whisper gagal (jangan mengarang timestamp palsu): ${it.message}")
        }

        var finalWords = res.words
        var finalText = res.text
        var aiProofreadApplied = false
        var aiProofreadCorrections = 0
        var aiProofreadNote: String? = null
        val windowDurSec = if (endSec != null && startSec != null && endSec > startSec) {
            endSec - startSec
        } else {
            res.durationSec
        }
        if (proofreadWithAi && finalWords.isNotEmpty() && ctx.settings.apiKey.isNotBlank()) {
            if (windowDurSec <= 360.0) {
                ctx.onStatus("Mengoreksi ejaan & bahasa gaul caption langsung dari audio asli…")
                val mp3Res = ctx.runtime.daytonaClient.extractSpeechMp3Base64InSandbox(
                    sandboxId = sandboxId,
                    remotePath = remotePath,
                    startSec = startSec,
                    endSec = endSec,
                    apiKey = ctx.settings.daytonaApiKey,
                    apiUrl = ctx.settings.daytonaApiUrl,
                )
                mp3Res.fold(
                    onSuccess = { mp3B64 ->
                        val proofRes = SingleTurnAiService.proofreadWhisperCaptionsWithAudio(
                            runtime = ctx.runtime,
                            mp3Base64 = mp3B64,
                            words = finalWords,
                            languageHint = language ?: res.language,
                            contextPrompt = initialPrompt,
                            rawApiKeys = ctx.settings.apiKey,
                            model = ctx.preferredModel,
                            geminiBaseUrl = ctx.settings.geminiBaseUrl,
                            censorProfanity = censorProfanity,
                        )
                        proofRes.fold(
                            onSuccess = { pr ->
                                finalWords = pr.words
                                if (pr.correctionsApplied > 0) {
                                    finalText = finalWords.joinToString(" ") { it.text }.trim()
                                }
                                aiProofreadApplied = true
                                aiProofreadCorrections = pr.correctionsApplied
                                aiProofreadNote = pr.note
                            },
                            onFailure = { err ->
                                aiProofreadNote = "Koreksi audio Gemini dilewati: ${err.message}"
                            },
                        )
                    },
                    onFailure = { err ->
                        aiProofreadNote = "Ekstraksi MP3 untuk koreksi Gemini dilewati: ${err.message}"
                    },
                )
            } else {
                aiProofreadNote = "Durasi audio (${windowDurSec.roundToLong()}s) melebihi 360s; gunakan rentang startSec/endSec per klip agar koreksi audio AI tetap presisi."
            }
        } else if (proofreadWithAi && ctx.settings.apiKey.isBlank()) {
            aiProofreadNote = "Koreksi audio Gemini dilewati karena API Key Gemini kosong."
        }

        val shift = if (shiftByStartSec && startSec != null && startSec.isFinite() && startSec > 0.0) startSec else 0.0
        var writtenCaptionsPath: String? = null
        var syncWarn: String? = null
        if (writeCaptionsTs) {
            val rawCues = finalWords.map { w ->
                val sMs = max(0L, ((w.startSec - shift) * 1000.0).roundToLong())
                val eMs = max(sMs + 20L, ((w.endSec - shift) * 1000.0).roundToLong())
                RemotionCaptionCue(text = w.text, startMs = sMs, endMs = eMs)
            }
            val cues = RemotionAudioGenerator.normalizeMonotonicCues(rawCues)
            val maxEndMs = cues.maxOfOrNull { it.endMs } ?: 0L
            val durFrames = if (maxEndMs > 0L) ceil((maxEndMs / 1000.0) * fps).toInt() else 0
            val capTs = RemotionAudioGenerator.buildCaptionsTsFile(
                cues = cues,
                fps = fps,
                audioPath = "",
                durationFrames = durFrames,
            )
            val updatedWs = WorkspaceEngine.upsertWorkspaceFile(ws, rawCapPath, capTs)
            val (syncedWs, warn) = if (ctx.deferVmSync) {
                updatedWs to null
            } else {
                syncWorkspaceWriteThroughToVm(
                    runtime = ctx.runtime,
                    ws = updatedWs,
                    settings = ctx.settings,
                    onStatus = ctx.onStatus,
                )
            }
            ctx.onWorkspaceUpdate(syncedWs)
            writtenCaptionsPath = rawCapPath
            syncWarn = warn
        }

        val shownWords = finalWords.take(MAX_RETURNED_WHISPER_WORDS)
        val wordsArr = JSONArray().apply {
            for (w in shownWords) {
                val s = max(0.0, w.startSec - shift)
                val e = max(s + 0.02, w.endSec - shift)
                put(
                    JSONObject()
                        .put("text", w.text)
                        .put("startSec", (s * 1000.0).roundToLong() / 1000.0)
                        .put("endSec", (e * 1000.0).roundToLong() / 1000.0)
                        .put("confidence", (w.confidence * 1000.0).roundToLong() / 1000.0),
                )
            }
        }
        val lowConfArr = JSONArray().apply {
            for (w in finalWords.filter { it.confidence < WHISPER_LOW_CONFIDENCE_THRESHOLD }.take(60)) {
                val s = max(0.0, w.startSec - shift)
                put(
                    JSONObject()
                        .put("text", w.text)
                        .put("startSec", (s * 1000.0).roundToLong() / 1000.0)
                        .put("confidence", (w.confidence * 1000.0).roundToLong() / 1000.0),
                )
            }
        }
        val aiSummaryTag = if (aiProofreadApplied) " • koreksi AI: $aiProofreadCorrections kata" else ""
        val out = JSONObject()
            .put("ok", true)
            .put("action", "transcribe")
            .put("model", res.model)
            .put("language", res.language)
            .put("languageProbability", res.languageProbability)
            .put("durationSec", res.durationSec)
            .put("text", finalText)
            .put("captionsCount", finalWords.size)
            .put("avgConfidence", res.avgConfidence)
            .put("lowConfidenceCount", finalWords.count { it.confidence < WHISPER_LOW_CONFIDENCE_THRESHOLD })
            .put("lowConfidenceWords", lowConfArr)
            .put("audioPreprocessed", res.audioPreprocessed)
            .put("usedVadFallback", res.usedVadFallback)
            .put("aiProofreadApplied", aiProofreadApplied)
            .put("aiProofreadCorrections", aiProofreadCorrections)
            .put("censorProfanity", censorProfanity)
            .put("censorProfanityApplied", aiProofreadApplied && censorProfanity)
            .put("truncatedWords", finalWords.size > shownWords.size)
            .put("words", wordsArr)
            .put("summary", "Transkrip ${res.language.ifBlank { "auto" }}: ${finalWords.size} kata (${res.model}, conf ${(res.avgConfidence * 100).roundToLong()}%$aiSummaryTag)")
        if (!aiProofreadNote.isNullOrBlank()) {
            out.put("aiProofreadNote", aiProofreadNote)
        }
        if (writtenCaptionsPath != null) {
            out.put("captionsPath", writtenCaptionsPath)
        }
        if (!syncWarn.isNullOrBlank()) {
            out.put("syncWarning", syncWarn)
        }
        return AgentToolResult(true, out)
    }

    private suspend fun handleCutClip(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val outputName = sanitizeClipOutputName(args.optString("outputName"), "clip_01")
        val outputRelPath = "public/clips/$outputName"
        val makeProxy = args.optBoolean("makeProxy", true)
        val proxyRelPath = if (makeProxy) "public/clips/${outputName.removeSuffix(".mp4")}_proxy.mp4" else null
        val fps = args.optInt("fps", 30).coerceIn(15, 60)
        val normalizeLoudness = args.optBoolean("normalizeLoudness", true)
        val targetLufs = if (args.has("targetLufs") && !args.isNull("targetLufs")) args.optDouble("targetLufs", -14.0) else -14.0
        val maxWidth = if (args.has("maxWidth") && !args.isNull("maxWidth")) args.optInt("maxWidth", 0).takeIf { it > 0 } else null
        val gradeObj = args.optJSONObject("colorGrade")
        val colorContrast = gradeObj?.takeIf { it.has("contrast") && !it.isNull("contrast") }?.optDouble("contrast", 1.0)
        val colorSaturate = gradeObj?.takeIf { it.has("saturate") && !it.isNull("saturate") }?.optDouble("saturate", 1.0)
        val colorBrightness = gradeObj?.takeIf { it.has("brightness") && !it.isNull("brightness") }?.optDouble("brightness", 1.0)
        val audioFx = args.optString("audioFx", "none").trim().lowercase(Locale.US).ifBlank { "none" }
        val videoFilterPreset = args.optString("videoFilterPreset", "none").trim().lowercase(Locale.US).ifBlank { "none" }
        val lookPreset = args.optString("lookPreset", "none").trim().lowercase(Locale.US).ifBlank { "none" }
        val rawLutPreset = args.optString("lutPreset", "").trim().takeIf { it.isNotBlank() }
        val lutPreset = rawLutPreset?.let { raw ->
            RemotionLutCatalog.normalizeLutId(raw)
                ?: return err("lutPreset tidak dikenal: '$raw'. Pilihan valid: ${RemotionLutCatalog.SUPPORTED_LUT_IDS.joinToString(", ")}.")
        }
        val lutIntensity = if (args.has("lutIntensity") && !args.isNull("lutIntensity")) {
            args.optDouble("lutIntensity", 1.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0
        } else {
            1.0
        }
        val lutPath = args.optString("lutPath", "").trim().takeIf { it.isNotBlank() }
        val isBuiltinLutPath = lutPath?.lowercase(Locale.US)?.startsWith(RemotionLutCatalog.BUILTIN_PREFIX) == true
        if (isBuiltinLutPath && RemotionLutCatalog.normalizeLutId(lutPath) == null) {
            return err("lutPath built-in tidak dikenal: '$lutPath'. Pilihan valid: ${RemotionLutCatalog.SUPPORTED_LUT_IDS.joinToString(", ")}.")
        }
        val customLutOverride = lutPath != null && !isBuiltinLutPath
        val voiceCleanup = args.optBoolean("voiceCleanup", false)
        val speedFactor = if (args.has("speedFactor") && !args.isNull("speedFactor")) {
            args.optDouble("speedFactor", Double.NaN).takeIf { it.isFinite() }
        } else {
            null
        }
        val flipH = args.optBoolean("flipH", false)
        val flipV = args.optBoolean("flipV", false)
        val rotateDeg = args.optInt("rotateDeg", 0)
        if (rotateDeg !in setOf(0, 90, 180, 270, -90, 360, -180, -270)) {
            return err("rotateDeg tidak valid: $rotateDeg. Nilai valid: 0, 90, 180, 270, atau -90.")
        }
        val vignette = if (args.has("vignette") && !args.isNull("vignette")) {
            args.optDouble("vignette", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        } else {
            0.0
        }
        val denoiseVideo = args.optBoolean("denoiseVideo", false)
        val fadeInSec = if (args.has("fadeInSec") && !args.isNull("fadeInSec")) {
            args.optDouble("fadeInSec", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 10.0) ?: 0.0
        } else {
            0.0
        }
        val fadeOutSec = if (args.has("fadeOutSec") && !args.isNull("fadeOutSec")) {
            args.optDouble("fadeOutSec", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 10.0) ?: 0.0
        } else {
            0.0
        }
        val reverse = args.optBoolean("reverse", false)
        val blurBackdropFill = args.optBoolean("blurBackdropFill", false)
        val targetWidth = if (blurBackdropFill) {
            args.optInt("targetWidth", 1080).coerceIn(320, 3840)
        } else if (args.has("targetWidth") && !args.isNull("targetWidth")) {
            args.optInt("targetWidth", 0).takeIf { it >= 320 }
        } else {
            null
        }
        val targetHeight = if (blurBackdropFill) {
            args.optInt("targetHeight", 1920).coerceIn(320, 3840)
        } else if (args.has("targetHeight") && !args.isNull("targetHeight")) {
            args.optInt("targetHeight", 0).takeIf { it >= 320 }
        } else {
            null
        }

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        val daytona = ctx.runtime.daytonaClient
        val settings = ctx.settings

        val explicitSegsArr = args.optJSONArray("segments")
        val segments: List<ClipSegmentSpec> = if (explicitSegsArr != null && explicitSegsArr.length() > 0) {
            buildList(explicitSegsArr.length()) {
                for (i in 0 until explicitSegsArr.length()) {
                    val obj = explicitSegsArr.optJSONObject(i) ?: continue
                    val s = obj.optDouble("startSec", Double.NaN)
                    val e = obj.optDouble("endSec", Double.NaN)
                    if (s.isFinite() && e.isFinite() && e > s) {
                        add(ClipSegmentSpec(max(0.0, s), e))
                    }
                }
            }
        } else if (args.has("startSec") && args.has("endSec")) {
            val s = args.optDouble("startSec", Double.NaN)
            val e = args.optDouble("endSec", Double.NaN)
            if (!s.isFinite() || !e.isFinite() || e <= s) {
                return err("startSec dan endSec harus angka valid dengan endSec > startSec.")
            }
            if (args.optBoolean("trimSilences", false)) {
                val genre = args.optString("genreProfile", "")
                val minSil = if (args.has("minSilenceSec") && !args.isNull("minSilenceSec")) {
                    args.optDouble("minSilenceSec", defaultSilenceForGenre(genre))
                } else {
                    defaultSilenceForGenre(genre)
                }
                val noiseDb = if (args.has("noiseDb") && !args.isNull("noiseDb")) args.optDouble("noiseDb", -32.0) else -32.0
                val pad = if (args.has("paddingSec") && !args.isNull("paddingSec")) args.optDouble("paddingSec", 0.08) else 0.08
                ctx.onStatus("Mendeteksi jeda hening sebelum memotong klip…")
                val probe = daytona.probeVideoInSandbox(
                    sandboxId = sandboxId,
                    remotePath = remotePath,
                    noiseDb = noiseDb,
                    minSilenceSec = minSil,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).getOrElse { return err("Probe silence sebelum cut_clip gagal: ${it.message}") }
                computeNonSilentSegments(probe.durationSec, probe.silences, max(0.0, s), e, pad)
            } else {
                listOf(ClipSegmentSpec(max(0.0, s), e))
            }
        } else {
            return err("Berikan 'segments' atau pasangan 'startSec' dan 'endSec'.")
        }

        if (segments.isEmpty()) {
            return err("Tidak ada segmen valid untuk dipotong.")
        }

        ctx.onStatus("Memotong & menormalisasi $outputName (CFR ${fps}fps)…")
        val cut = daytona.cutAndNormalizeClipInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            outputRelPath = outputRelPath,
            segments = segments,
            fps = fps,
            normalizeLoudness = normalizeLoudness,
            targetLufs = targetLufs,
            makeProxy = makeProxy,
            proxyRelPath = proxyRelPath,
            maxWidth = maxWidth,
            colorContrast = colorContrast,
            colorSaturate = colorSaturate,
            colorBrightness = colorBrightness,
            audioFx = audioFx,
            videoFilterPreset = videoFilterPreset,
            lookPreset = lookPreset,
            lutPath = lutPath,
            lutPreset = lutPreset,
            lutIntensity = lutIntensity,
            voiceCleanup = voiceCleanup,
            speedFactor = speedFactor,
            flipH = flipH,
            flipV = flipV,
            rotateDeg = rotateDeg,
            vignette = vignette,
            denoiseVideo = denoiseVideo,
            fadeInSec = fadeInSec,
            fadeOutSec = fadeOutSec,
            reverse = reverse,
            blurBackdropFill = blurBackdropFill,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        ).getOrElse { return err("Potong klip gagal: ${it.message}") }

        val nextTree = (ws.vmFileTree + listOfNotNull(cut.outputRelPath, cut.proxyRelPath)).distinct().sorted()
        ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sandboxId, vmBacked = true, vmFileTree = nextTree))

        val cutAspectRec = resolveEffectiveVideoAspect(cut.width, cut.height, 0)
        val out = JSONObject()
            .put("ok", true)
            .put("action", "cut_clip")
            .put("outputRelPath", cut.outputRelPath)
            .put("staticFileArg", cut.outputRelPath.removePrefix("public/"))
            .put("outputSizeBytes", cut.outputSizeBytes)
            .put("durationSec", cut.durationSec)
            .put("width", cut.width)
            .put("height", cut.height)
            .put("orientation", cutAspectRec.orientation)
            .put("suggestedAspect", cutAspectRec.suggestedAspect)
            .put("fps", cut.fps)
            .put("hasAudio", cut.hasAudio)
            .put("colorGradeBaked", cut.colorGradeBaked)
            .put("segmentCount", segments.size)
            .put(
                "summary",
                "Klip $outputName siap (${cut.durationSec}s, ${cut.width}x${cut.height} ${cutAspectRec.suggestedAspect}, ${StudioFormatUtils.formatBytes(cut.outputSizeBytes)}, ${cut.fps}fps)",
            )
        if (segments.size > 1 || args.optBoolean("trimSilences", false)) {
            out.put(
                "syncTip",
                "Klip telah dipotong/di-trim silence. Wajib jalankan transcribe(remotePath='${cut.outputRelPath}', writeCaptionsTs=true, shiftByStartSec=false) langsung pada klip hasil potong agar auto-caption 100% sinkron dengan audio final.",
            )
        }
        if (audioFx != "none") out.put("audioFx", audioFx)
        if (videoFilterPreset != "none") out.put("videoFilterPreset", videoFilterPreset)
        if (lookPreset != "none") out.put("lookPreset", lookPreset)
        val echoedLutPreset = when {
            customLutOverride -> null
            lutPreset != null -> lutPreset
            isBuiltinLutPath -> RemotionLutCatalog.normalizeLutId(lutPath)
            else -> null
        }
        if (echoedLutPreset != null) {
            out.put("lutPreset", echoedLutPreset)
            out.put("lutIntensity", lutIntensity)
        }
        if (lutPath != null) out.put("lutPath", lutPath)
        if (cut.lutApplied) out.put("lutApplied", true)
        if (voiceCleanup) out.put("voiceCleanup", true)
        if (speedFactor != null) out.put("speedFactor", speedFactor)
        if (flipH) out.put("flipH", true)
        if (flipV) out.put("flipV", true)
        if (rotateDeg != 0) out.put("rotateDeg", rotateDeg)
        if (vignette > 0.01) out.put("vignette", vignette)
        if (denoiseVideo) out.put("denoiseVideo", true)
        if (fadeInSec >= 0.05) out.put("fadeInSec", fadeInSec)
        if (fadeOutSec >= 0.05) out.put("fadeOutSec", fadeOutSec)
        if (reverse) out.put("reverse", true)
        if (blurBackdropFill) out.put("blurBackdropFill", true)
        if (!cut.proxyRelPath.isNullOrBlank()) {
            out.put("proxyRelPath", cut.proxyRelPath)
            out.put("proxyStaticFileArg", cut.proxyRelPath.removePrefix("public/"))
            out.put("proxySizeBytes", cut.proxySizeBytes ?: 0L)
        }
        return AgentToolResult(true, out)
    }

    private suspend fun handleDetectScenes(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val threshold = if (args.has("threshold") && !args.isNull("threshold")) args.optDouble("threshold", 27.0) else 27.0
        val minSceneLenSec = if (args.has("minSceneLenSec") && !args.isNull("minSceneLenSec")) args.optDouble("minSceneLenSec", 0.6) else 0.6
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec") else null
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec") else null

        val (_, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Mendeteksi potongan adegan dengan PySceneDetect…")
        val res = ctx.runtime.daytonaClient.detectScenesInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            threshold = threshold,
            minSceneLenSec = minSceneLenSec,
            startSec = startSec,
            endSec = endSec,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse { return err("Deteksi adegan gagal: ${it.message}") }

        val scenesArr = JSONArray().apply {
            for (sc in res.scenes) {
                put(
                    JSONObject()
                        .put("index", sc.index)
                        .put("startSec", sc.startSec)
                        .put("endSec", sc.endSec)
                        .put("durationSec", sc.durationSec)
                        .put("startFrame", sc.startFrame)
                        .put("endFrame", sc.endFrame),
                )
            }
        }
        val cutsArr = JSONArray().apply { res.cutTimesSec.forEach { put(it) } }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "detect_scenes")
                .put("remotePath", res.remotePath)
                .put("detector", res.detector)
                .put("threshold", res.threshold)
                .put("durationSec", res.durationSec)
                .put("sceneCount", res.scenes.size)
                .put("scenes", scenesArr)
                .put("cutTimesSec", cutsArr)
                .put("summary", "${res.scenes.size} adegan terdeteksi (${res.detector})"),
        )
    }

    private suspend fun handleTrackFaces(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val sampleFps = if (args.has("sampleFps") && !args.isNull("sampleFps")) args.optDouble("sampleFps", 3.0) else 3.0
        val minConfidence = if (args.has("minConfidence") && !args.isNull("minConfidence")) args.optDouble("minConfidence", 0.5) else 0.5
        val emaAlpha = if (args.has("emaAlpha") && !args.isNull("emaAlpha")) args.optDouble("emaAlpha", 0.24) else 0.24
        val deadzoneX = if (args.has("deadzoneX") && !args.isNull("deadzoneX")) args.optDouble("deadzoneX", 0.045) else 0.045
        val deadzoneY = if (args.has("deadzoneY") && !args.isNull("deadzoneY")) args.optDouble("deadzoneY", 0.06) else 0.06
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec") else null
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec") else null
        val cutsArrIn = args.optJSONArray("sceneCutTimesSec")
        val sceneCuts = if (cutsArrIn != null) {
            buildList(cutsArrIn.length()) {
                for (i in 0 until cutsArrIn.length()) {
                    val v = cutsArrIn.optDouble(i, Double.NaN)
                    if (v.isFinite() && v > 0.0) add(v)
                }
            }
        } else {
            emptyList()
        }

        val (_, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Melacak wajah pembicara dengan MediaPipe (${sampleFps} fps)…")
        val res = ctx.runtime.daytonaClient.trackFacesInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            sampleFps = sampleFps,
            startSec = startSec,
            endSec = endSec,
            minConfidence = minConfidence,
            emaAlpha = emaAlpha,
            deadzoneX = deadzoneX,
            deadzoneY = deadzoneY,
            sceneCutTimesSec = sceneCuts,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse {
            return err("Pelacakan wajah gagal (jangan mengarang koordinat wajah palsu): ${it.message}")
        }

        val kfArr = JSONArray().apply {
            for (kf in res.keyframes) {
                val obj = JSONObject()
                    .put("timeSec", kf.timeSec)
                    .put("focusX", kf.focusX)
                    .put("focusY", kf.focusY)
                    .put("confidence", kf.confidence)
                    .put("faceCount", kf.faceCount)
                if (kf.faces.isNotEmpty()) {
                    val fArr = JSONArray()
                    for (fb in kf.faces.take(4)) {
                        fArr.put(
                            JSONObject()
                                .put("x", fb.x)
                                .put("y", fb.y)
                                .put("w", fb.w)
                                .put("h", fb.h),
                        )
                    }
                    obj.put("faces", fArr)
                }
                put(obj)
            }
        }
        val wideArr = JSONArray().apply {
            for (wr in res.wideShotRanges) {
                val rangeLayout = when {
                    wr.maxFaceCount >= 3 -> "grid-3"
                    wr.maxFaceCount == 2 -> "grid-2"
                    else -> "contain"
                }
                put(
                    JSONObject()
                        .put("startSec", wr.startSec)
                        .put("endSec", wr.endSec)
                        .put("maxFaceCount", wr.maxFaceCount)
                        .put("avgFaceCount", wr.avgFaceCount)
                        .put("objectFit", "contain")
                        .put("layout", rangeLayout),
                )
            }
        }
        val firstKf = res.keyframes.firstOrNull()
        val reframeObj = JSONObject()
            .put("focusX", firstKf?.focusX ?: 0.5)
            .put("focusY", firstKf?.focusY ?: 0.38)
            .put("objectFit", res.dominantObjectFit)
            .put("autoObjectFit", true)
            .put("wideShotLayout", res.recommendedWideShotLayout)
            .put("keyframes", kfArr)
            .put("wideShotRanges", wideArr)

        val wideSummary = if (res.wideShotRanges.isNotEmpty()) {
            " • ${res.wideShotRanges.size} wide-shot (${res.recommendedWideShotLayout})"
        } else {
            ""
        }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "track_faces")
                .put("remotePath", res.remotePath)
                .put("backend", res.backend)
                .put("sampleFps", res.sampleFps)
                .put("durationSec", res.durationSec)
                .put("width", res.width)
                .put("height", res.height)
                .put("sampleCount", res.sampleCount)
                .put("detectedCount", res.detectedCount)
                .put("keyframeCount", res.keyframes.size)
                .put("wideShotCount", res.wideShotRanges.size)
                .put("dominantObjectFit", res.dominantObjectFit)
                .put("recommendedWideShotLayout", res.recommendedWideShotLayout)
                .put("keyframes", kfArr)
                .put("wideShotRanges", wideArr)
                .put("reframe", reframeObj)
                .put(
                    "summary",
                    "${res.detectedCount}/${res.sampleCount} frame terdeteksi -> ${res.keyframes.size} keyframe$wideSummary (${res.backend})",
                ),
        )
    }

    private suspend fun handleAnalyzeAudioBeats(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec") else null
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec") else null
        val maxBeats = args.optInt("maxBeats", 180).coerceIn(12, 600)
        val maxPeaks = args.optInt("maxPeaks", 40).coerceIn(4, 120)

        val (_, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Menganalisis BPM, beat markers & puncak energi audio…")
        val res = ctx.runtime.daytonaClient.analyzeAudioBeatsInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            startSec = startSec,
            endSec = endSec,
            maxBeats = maxBeats,
            maxPeaks = maxPeaks,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse {
            return err("Analisis beat audio gagal (jangan mengarang beat palsu): ${it.message}")
        }

        val beatsArr = JSONArray().apply { res.beatTimesSec.forEach { put(it) } }
        val peaksArr = JSONArray().apply { res.energyPeaksSec.forEach { put(it) } }
        val bucketsArr = JSONArray().apply { res.rmsBuckets.forEach { put(it) } }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "analyze_audio_beats")
                .put("remotePath", res.remotePath)
                .put("durationSec", res.durationSec)
                .put("bpm", res.bpm)
                .put("bpmConfidence", res.bpmConfidence)
                .put("beatCount", res.beatTimesSec.size)
                .put("beatMarkersSec", beatsArr)
                .put("energyPeaksSec", peaksArr)
                .put("rmsBuckets", bucketsArr)
                .put("backend", res.backend)
                .put(
                    "summary",
                    "BPM ${res.bpm} (conf ${(res.bpmConfidence * 100).roundToLong()}%) • ${res.beatTimesSec.size} beats • ${res.energyPeaksSec.size} energy peaks",
                ),
        )
    }

    private suspend fun handlePrecompositeGrid(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val facesArr = args.optJSONArray("faces")
            ?: return err("Parameter 'faces' (array 2-3 bounding box wajah dari track_faces) wajib diisi.")
        val faces = buildList {
            for (i in 0 until facesArr.length()) {
                val obj = facesArr.optJSONObject(i) ?: continue
                val x = obj.optDouble("x", Double.NaN)
                val y = obj.optDouble("y", Double.NaN)
                val w = obj.optDouble("w", Double.NaN)
                val h = obj.optDouble("h", Double.NaN)
                if (x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite() && w > 0.01 && h > 0.01) {
                    add(FaceBox(x = x, y = y, w = w, h = h))
                }
            }
        }
        if (faces.size < 2) {
            return err("Minimal 2 koordinat wajah valid diperlukan untuk precomposite_grid.")
        }
        val layout = args.optString("layout", if (faces.size >= 3) "grid-3" else "grid-2")
            .trim()
            .lowercase(Locale.US)
            .let { if (it == "grid-2") "grid-2" else "grid-3" }
        val targetWidth = args.optInt("targetWidth", 1080).coerceIn(320, 3840)
        val targetHeight = args.optInt("targetHeight", 1920).coerceIn(320, 3840)
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec") else null
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec") else null
        val fps = args.optInt("fps", 30).coerceIn(15, 60)
        val makeProxy = args.optBoolean("makeProxy", true)
        val rawOutName = args.optString("outputName", "clip_grid.mp4").ifBlank { "clip_grid.mp4" }
        val safeOutName = sanitizeClipOutputName(rawOutName)
        val outputRelPath = "public/clips/$safeOutName"
        val proxyRelPath = if (makeProxy) {
            val base = safeOutName.substringBeforeLast('.')
            "public/clips/${base}_proxy.mp4"
        } else {
            null
        }

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Membakar $layout ke 1 MP4 via FFmpeg ($safeOutName)…")
        val res = ctx.runtime.daytonaClient.precompositeGridInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            outputRelPath = outputRelPath,
            faces = faces,
            layout = layout,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            startSec = startSec,
            endSec = endSec,
            fps = fps,
            makeProxy = makeProxy,
            proxyRelPath = proxyRelPath,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
            onProgressOutput = { ctx.onStatus("FFmpeg precomposite_grid…") },
        ).getOrElse { return err("precomposite_grid gagal: ${it.message}") }

        val nextTree = (ws.vmFileTree + listOfNotNull(res.outputRelPath, res.proxyRelPath)).distinct().sorted()
        ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sandboxId, vmBacked = true, vmFileTree = nextTree))

        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "precomposite_grid")
                .put("outputRelPath", res.outputRelPath)
                .put("sourcePath", res.outputRelPath.removePrefix("public/"))
                .put("proxyRelPath", res.proxyRelPath ?: JSONObject.NULL)
                .put("proxyPath", res.proxyRelPath?.removePrefix("public/") ?: JSONObject.NULL)
                .put("layout", layout)
                .put("panelCount", if (layout == "grid-3" && faces.size >= 3) 3 else 2)
                .put("width", res.width)
                .put("height", res.height)
                .put("fps", res.fps)
                .put("durationSec", res.durationSec)
                .put("hasAudio", res.hasAudio)
                .put("outputSizeBytes", res.outputSizeBytes)
                .put("summary", "$layout baked → ${res.outputRelPath} (${res.width}×${res.height}, ${res.durationSec}s)"),
        )
    }

    private suspend fun handleIsolateSubject(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec") else null
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec") else null
        val fps = args.optInt("fps", 30).coerceIn(15, 60)
        val maxWidth = args.optInt("maxWidth", 1080).coerceIn(320, 1920)
        val threshold = args.optDouble("threshold", 0.5).coerceIn(0.15, 0.85)
        val makeProxy = args.optBoolean("makeProxy", true)
        val rawOutName = args.optString("outputName", "clip_fg_mask.webm").ifBlank { "clip_fg_mask.webm" }
        val safeOutName = sanitizeMaskOutputName(rawOutName)
        val outputRelPath = "public/clips/$safeOutName"
        val proxyRelPath = if (makeProxy) {
            val base = safeOutName.substringBeforeLast('.')
            "public/clips/${base}_proxy.webm"
        } else {
            null
        }

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Memisahkan subjek (MediaPipe Selfie Segmenter) → $safeOutName…")
        val res = ctx.runtime.daytonaClient.isolateSubjectInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            outputRelPath = outputRelPath,
            proxyRelPath = proxyRelPath,
            startSec = startSec,
            endSec = endSec,
            fps = fps,
            maxWidth = maxWidth,
            threshold = threshold,
            makeProxy = makeProxy,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
            onProgressOutput = { ctx.onStatus("Segmentasi subjek VP9 alpha…") },
        ).getOrElse { return err("isolate_subject gagal: ${it.message}") }

        val nextTree = (ws.vmFileTree + listOfNotNull(res.outputRelPath, res.proxyRelPath)).distinct().sorted()
        ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sandboxId, vmBacked = true, vmFileTree = nextTree))

        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "isolate_subject")
                .put("outputRelPath", res.outputRelPath)
                .put("foregroundMaskPath", res.outputRelPath.removePrefix("public/"))
                .put("proxyRelPath", res.proxyRelPath ?: JSONObject.NULL)
                .put("foregroundMaskProxyPath", res.proxyRelPath?.removePrefix("public/") ?: JSONObject.NULL)
                .put("backend", res.backend)
                .put("width", res.width)
                .put("height", res.height)
                .put("fps", res.fps)
                .put("frameCount", res.frameCount)
                .put("durationSec", res.durationSec)
                .put("outputSizeBytes", res.outputSizeBytes)
                .put("summary", "Subject cutout siap → ${res.outputRelPath} (${res.width}×${res.height}, ${res.frameCount}f, ${res.durationSec}s)"),
        )
    }

    private suspend fun handleExtractFrame(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val timesArr = args.optJSONArray("timesSec")
        val times: List<Double> = if (timesArr != null && timesArr.length() > 0) {
            buildList {
                for (i in 0 until timesArr.length()) {
                    val t = timesArr.optDouble(i, Double.NaN)
                    if (t.isFinite() && t >= 0.0) add(t)
                }
            }
        } else if (args.has("startSec") && !args.isNull("startSec")) {
            val t = args.optDouble("startSec", Double.NaN)
            if (t.isFinite() && t >= 0.0) listOf(t) else emptyList()
        } else {
            listOf(0.5)
        }
        if (times.isEmpty()) return err("Berikan 'timesSec' atau 'startSec' yang valid (>= 0).")
        val prefix = sanitizeAssetImagePrefix(args.optString("outputName"), "frame")
        val rawFormat = args.optString("imageFormat", "jpg").trim().lowercase(Locale.US).ifBlank { "jpg" }
        val imageFormat = when (rawFormat) {
            "jpg", "jpeg" -> "jpg"
            "png" -> "png"
            else -> return err("imageFormat tidak didukung: '$rawFormat'. Pilihan valid: jpg atau png.")
        }
        val maxWidth = if (args.has("maxWidth") && !args.isNull("maxWidth")) args.optInt("maxWidth", 0).takeIf { it >= 160 } else null

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Mengekstrak ${times.size} frame dari ${remotePath.substringAfterLast('/')}…")
        val res = ctx.runtime.daytonaClient.extractFramesInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            outputPrefix = prefix,
            timesSec = times,
            imageFormat = imageFormat,
            maxWidth = maxWidth,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse { return err("extract_frame gagal: ${it.message}") }

        val nextTree = (ws.vmFileTree + res.frames.map { it.relPath }).distinct().sorted()
        ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sandboxId, vmBacked = true, vmFileTree = nextTree))

        val framesJson = JSONArray()
        res.frames.forEach { f ->
            framesJson.put(
                JSONObject()
                    .put("relPath", f.relPath)
                    .put("staticFileArg", f.relPath.removePrefix("public/"))
                    .put("timeSec", f.timeSec)
                    .put("sizeBytes", f.sizeBytes)
                    .put("width", f.width)
                    .put("height", f.height),
            )
        }
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "extract_frame")
                .put("frames", framesJson)
                .put("count", res.frames.size)
                .put("summary", "${res.frames.size} frame diekstrak ke public/assets/ ($imageFormat)."),
        )
    }

    private suspend fun handleExportGif(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val outputName = sanitizeGifOutputName(args.optString("outputName"), "clip_loop")
        val outputRelPath = "public/clips/$outputName"
        val startSec = if (args.has("startSec") && !args.isNull("startSec")) args.optDouble("startSec", 0.0) else 0.0
        val endSec = if (args.has("endSec") && !args.isNull("endSec")) args.optDouble("endSec", Double.NaN).takeIf { it.isFinite() } else null
        val gifWidth = args.optInt("gifWidth", 480).coerceIn(160, 1280)
        val gifFps = args.optInt("gifFps", 12).coerceIn(5, 25)

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Mengekspor GIF $outputName (${gifWidth}px @ ${gifFps}fps)…")
        val res = ctx.runtime.daytonaClient.exportGifInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            outputRelPath = outputRelPath,
            startSec = startSec,
            endSec = endSec,
            width = gifWidth,
            fps = gifFps,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse { return err("export_gif gagal: ${it.message}") }

        val nextTree = (ws.vmFileTree + res.outputRelPath).distinct().sorted()
        ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sandboxId, vmBacked = true, vmFileTree = nextTree))

        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "export_gif")
                .put("outputRelPath", res.outputRelPath)
                .put("staticFileArg", res.outputRelPath.removePrefix("public/"))
                .put("outputSizeBytes", res.outputSizeBytes)
                .put("durationSec", res.durationSec)
                .put("width", res.width)
                .put("height", res.height)
                .put("fps", res.fps)
                .put("summary", "GIF $outputName siap (${res.width}x${res.height}, ${res.fps}fps, ${StudioFormatUtils.formatBytes(res.outputSizeBytes)})."),
        )
    }

    private suspend fun handleStabilizeClip(args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val remotePath = args.optString("remotePath", "").trim()
        if (remotePath.isBlank()) return err("Parameter 'remotePath' wajib diisi.")
        val outputName = sanitizeClipOutputName(args.optString("outputName"), "clip_stab")
        val outputRelPath = "public/clips/$outputName"
        val makeProxy = args.optBoolean("makeProxy", true)
        val proxyRelPath = if (makeProxy) "public/clips/${outputName.removeSuffix(".mp4")}_proxy.mp4" else null
        val fps = args.optInt("fps", 30).coerceIn(15, 60)

        val (ws, sandboxId) = ensureSandbox(ctx).getOrElse { return err("Gagal menyiapkan Daytona VM: ${it.message}") }
        ctx.onStatus("Menstabilkan klip $outputName dengan FFmpeg deshake…")
        val res = ctx.runtime.daytonaClient.stabilizeClipInSandbox(
            sandboxId = sandboxId,
            remotePath = remotePath,
            outputRelPath = outputRelPath,
            fps = fps,
            makeProxy = makeProxy,
            proxyRelPath = proxyRelPath,
            apiKey = ctx.settings.daytonaApiKey,
            apiUrl = ctx.settings.daytonaApiUrl,
        ).getOrElse { return err("stabilize_clip gagal: ${it.message}") }

        val nextTree = (ws.vmFileTree + listOfNotNull(res.outputRelPath, res.proxyRelPath)).distinct().sorted()
        ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sandboxId, vmBacked = true, vmFileTree = nextTree))

        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("action", "stabilize_clip")
                .put("outputRelPath", res.outputRelPath)
                .put("staticFileArg", res.outputRelPath.removePrefix("public/"))
                .put("outputSizeBytes", res.outputSizeBytes)
                .put("durationSec", res.durationSec)
                .put("width", res.width)
                .put("height", res.height)
                .put("fps", res.fps)
                .put("hasAudio", res.hasAudio)
                .put("proxyRelPath", res.proxyRelPath ?: JSONObject.NULL)
                .put("summary", "Klip stabil $outputName siap (${res.durationSec}s, ${res.width}x${res.height}, ${res.fps}fps)."),
        )
    }

    private fun err(message: String): AgentToolResult =
        AgentToolResult(false, JSONObject().put("ok", false).put("error", message))
}

internal data class VideoAspectRecommendation(
    val displayWidth: Int,
    val displayHeight: Int,
    val orientation: String,
    val suggestedAspect: String,
    val suggestedLayoutMode: String,
)

internal fun resolveEffectiveVideoAspect(
    width: Int,
    height: Int,
    rotation: Int = 0,
): VideoAspectRecommendation {
    val normRot = ((rotation % 360) + 360) % 360
    val swap = abs(normRot - 90) <= 1 || abs(normRot - 270) <= 1
    val safeW = width.coerceAtLeast(0)
    val safeH = height.coerceAtLeast(0)
    val displayW = if (swap) safeH else safeW
    val displayH = if (swap) safeW else safeH
    if (displayW <= 0 || displayH <= 0) {
        return VideoAspectRecommendation(
            displayWidth = displayW,
            displayHeight = displayH,
            orientation = "unknown",
            suggestedAspect = "9:16",
            suggestedLayoutMode = "standard",
        )
    }
    val ratio = displayW.toDouble() / displayH.toDouble()
    return when {
        ratio >= 1.25 -> VideoAspectRecommendation(
            displayWidth = displayW,
            displayHeight = displayH,
            orientation = "landscape",
            suggestedAspect = "16:9",
            suggestedLayoutMode = "standard",
        )
        ratio <= 0.68 -> VideoAspectRecommendation(
            displayWidth = displayW,
            displayHeight = displayH,
            orientation = "portrait",
            suggestedAspect = "9:16",
            suggestedLayoutMode = "social",
        )
        ratio <= 0.88 -> VideoAspectRecommendation(
            displayWidth = displayW,
            displayHeight = displayH,
            orientation = "portrait",
            suggestedAspect = "4:5",
            suggestedLayoutMode = "social",
        )
        else -> VideoAspectRecommendation(
            displayWidth = displayW,
            displayHeight = displayH,
            orientation = "square",
            suggestedAspect = "1:1",
            suggestedLayoutMode = "standard",
        )
    }
}
