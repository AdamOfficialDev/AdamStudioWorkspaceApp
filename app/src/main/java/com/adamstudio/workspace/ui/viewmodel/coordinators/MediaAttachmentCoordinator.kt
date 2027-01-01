package com.adamstudio.workspace.ui.viewmodel.coordinators

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.IntentCompat
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.WavAudioRecorder
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.StudioImageCompressor
import com.adamstudio.workspace.harness.transport.FILES_API_ATTACHMENT_MAX_BYTES
import com.adamstudio.workspace.harness.transport.INLINE_ATTACHMENT_MAX_BYTES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

private sealed interface AttachmentLoadOutcome {
    data class Loaded(val attachment: Attachment) : AttachmentLoadOutcome
    data class Failed(val reason: String) : AttachmentLoadOutcome
}

private const val MAX_IMAGE_SOURCE_BYTES = 25_000_000L
private const val MAX_IMAGE_FINAL_BYTES = 3_500_000
private const val MAX_TEXT_READ_BYTES = 1_000_000
private const val STREAM_BUFFER_BYTES = 32 * 1024

/**
 * Coordinates audio recording/STT, TTS playback, prompt enhancement,
 * incoming Android share intents, and attachment loading/compression.
 */
internal class MediaAttachmentCoordinator(
    private val host: StudioCoordinatorHost,
    private val geminiEngine: GeminiEngine,
    private val wavRecorder: WavAudioRecorder,
    private val speechHelper: AndroidSpeechHelper,
    val ttsController: StudioTtsController,
) {
    private val _isRecordingAudio = MutableStateFlow(false)
    val isRecordingAudio: StateFlow<Boolean> = _isRecordingAudio.asStateFlow()

    private val _recordingSeconds = MutableStateFlow(0)
    val recordingSeconds: StateFlow<Int> = _recordingSeconds.asStateFlow()

    private val _isTranscribing = MutableStateFlow(false)
    val isTranscribing: StateFlow<Boolean> = _isTranscribing.asStateFlow()

    private val _transcribeStatus = MutableStateFlow("")
    val transcribeStatus: StateFlow<String> = _transcribeStatus.asStateFlow()

    private val _playingTtsMessageId = MutableStateFlow<String?>(null)
    val playingTtsMessageId: StateFlow<String?> = _playingTtsMessageId.asStateFlow()

    private var recordingTimerJob: Job? = null
    private var usingAndroidRecognizer = false
    @Volatile
    private var recordingOriginSessionKey: String? = null
    private val sttGeneration = AtomicLong(0L)

    init {
        ttsController.setStateListener { playingId ->
            _playingTtsMessageId.value = playingId
        }
    }

    fun syncForActiveSession(sessionKey: String) {
        val transcribingStatus = host.sessionRegistry.transcribingStatusBySession[sessionKey]
        _isTranscribing.value = transcribingStatus != null
        _transcribeStatus.value = transcribingStatus.orEmpty()
    }

    private fun setTranscribingFor(sessionKey: String, active: Boolean, status: String = "") {
        if (active) {
            host.sessionRegistry.transcribingStatusBySession[sessionKey] = status
        } else {
            host.sessionRegistry.transcribingStatusBySession.remove(sessionKey)
        }
        if (sessionKey == host.currentSessionKey()) {
            _isTranscribing.value = active
            _transcribeStatus.value = if (active) status else ""
        }
    }

    fun enhanceDraftPrompt() {
        val originKey = host.currentSessionKey()
        val originState = host.sessionRegistry.getComposerState(originKey)
        if (originState.isEnhancingPrompt) return
        val raw = originState.draft.trim()
        if (raw.length < 3) {
            host.showToast("Tulis minimal beberapa kata sebelum Enhance")
            return
        }
        val targetModel = host.conversations.value.find { it.id == originKey }?.model ?: host.activeModelId.value
        host.mutateComposerStateFor(originKey) { cur ->
            cur.copy(
                previousDraftBeforeEnhance = cur.draft,
                isEnhancingPrompt = true,
            )
        }
        host.scope.launch {
            val cfg = host.settings.value
            val res = geminiEngine.enhancePrompt(
                draft = raw,
                rawApiKeys = cfg.apiKey,
                model = targetModel,
                demoMode = cfg.demoMode,
                geminiBaseUrl = cfg.geminiBaseUrl,
            )
            host.mutateComposerStateFor(originKey) { cur ->
                val nextDraft = res.getOrNull() ?: cur.draft
                cur.copy(
                    draft = nextDraft,
                    isEnhancingPrompt = false,
                )
            }
            res.onSuccess {
                host.showToast("Prompt disempurnakan oleh AI")
            }.onFailure { err ->
                com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.MEDIA,
                    event = "prompt_enhance_fail",
                    message = err.message ?: "Gagal menyempurnakan prompt",
                    throwable = err,
                )
                host.showToast(err.message ?: "Gagal menyempurnakan prompt")
            }
        }
    }

    fun toggleSpeechRecording() {
        if (_isRecordingAudio.value) {
            stopAndProcessRecording()
            return
        }
        val originKey = host.currentSessionKey()
        if (host.sessionRegistry.transcribingStatusBySession.containsKey(originKey)) return
        val cfg = host.settings.value
        val useAi = cfg.sttMode == SttMode.AI && cfg.apiKey.isNotBlank()
        val myGen = sttGeneration.incrementAndGet()
        if (useAi) {
            val ok = wavRecorder.start()
            if (!ok) {
                com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.MEDIA,
                    event = "mic_start_fail",
                    message = "Gagal mengakses mikrofon perangkat untuk rekaman STT.",
                )
                host.showToast("Gagal mengakses mikrofon perangkat")
                return
            }
            usingAndroidRecognizer = false
            recordingOriginSessionKey = originKey
            _isRecordingAudio.value = true
            startRecordingTimer()
        } else {
            if (!speechHelper.isAvailable()) {
                host.showToast("SpeechRecognizer tidak tersedia. Gunakan mode Gemini AI Audio di Settings.")
                return
            }
            usingAndroidRecognizer = true
            recordingOriginSessionKey = originKey
            _isRecordingAudio.value = true
            startRecordingTimer()
            speechHelper.startListening(
                onResult = { text ->
                    if (sttGeneration.get() != myGen) return@startListening
                    _isRecordingAudio.value = false
                    recordingTimerJob?.cancel()
                    recordingOriginSessionKey = null
                    host.mutateComposerStateFor(originKey) { cur ->
                        val next = if (cur.draft.isBlank()) text else "${cur.draft.trimEnd()} $text"
                        cur.copy(draft = next)
                    }
                },
                onError = { err ->
                    if (sttGeneration.get() != myGen) return@startListening
                    _isRecordingAudio.value = false
                    recordingTimerJob?.cancel()
                    recordingOriginSessionKey = null
                    host.showToast(err)
                },
            )
        }
    }

    fun cancelRecording() {
        val wasActive = _isRecordingAudio.value || recordingOriginSessionKey != null
        sttGeneration.incrementAndGet()
        recordingTimerJob?.cancel()
        _isRecordingAudio.value = false
        _recordingSeconds.value = 0
        recordingOriginSessionKey = null
        if (!wasActive) return
        if (usingAndroidRecognizer) {
            speechHelper.stop()
        } else {
            wavRecorder.cancel()
        }
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        _recordingSeconds.value = 0
        recordingTimerJob = host.scope.launch {
            while (_isRecordingAudio.value) {
                delay(1000)
                _recordingSeconds.value += 1
            }
        }
    }

    private fun stopAndProcessRecording() {
        val originKey = recordingOriginSessionKey ?: host.currentSessionKey()
        val myGen = sttGeneration.get()
        recordingTimerJob?.cancel()
        _isRecordingAudio.value = false
        recordingOriginSessionKey = null
        if (usingAndroidRecognizer) {
            speechHelper.stop()
            return
        }
        val wavBytes = wavRecorder.stopAndEncodeWav()
        if (wavBytes.size < 1200) {
            host.showToast("Rekaman suara terlalu singkat")
            return
        }
        val targetModel = host.conversations.value.find { it.id == originKey }?.model ?: host.activeModelId.value
        val cfg = host.settings.value
        setTranscribingFor(originKey, true, "Mentranskrip WAV via Gemini AI…")
        host.scope.launch {
            try {
                val res = geminiEngine.transcribeWavAudio(
                    wavBytes = wavBytes,
                    rawApiKeys = cfg.apiKey,
                    model = targetModel,
                    geminiBaseUrl = cfg.geminiBaseUrl,
                )
                if (sttGeneration.get() != myGen) return@launch
                res.onSuccess { text ->
                    host.mutateComposerStateFor(originKey) { cur ->
                        val next = if (cur.draft.isBlank()) text else "${cur.draft.trimEnd()} $text"
                        cur.copy(draft = next)
                    }
                }.onFailure { err ->
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.MEDIA,
                        event = "stt_transcribe_fail",
                        message = err.message ?: "Transkripsi AI Audio gagal",
                        throwable = err,
                    )
                    host.showToast(err.message ?: "Transkripsi AI Audio gagal")
                }
            } finally {
                setTranscribingFor(originKey, false)
            }
        }
    }

    fun toggleSpeakMessage(messageId: String, markdown: String) {
        ttsController.speakMessage(messageId, markdown)
    }

    fun addAttachmentsFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val originKey = host.currentSessionKey()
        val targetModel = host.conversations.value.find { it.id == originKey }?.model ?: host.activeModelId.value
        host.scope.launch {
            val outcomes = withContext(Dispatchers.IO) {
                uris.take(6).map { readAttachmentFromUri(it) }
            }
            val loaded = outcomes.filterIsInstance<AttachmentLoadOutcome.Loaded>().map { it.attachment }
            val failures = outcomes.filterIsInstance<AttachmentLoadOutcome.Failed>()
            if (loaded.isEmpty()) {
                host.showToast(failures.firstOrNull()?.reason ?: "File tidak dapat dibaca atau format tidak didukung")
                return@launch
            }
            host.mutateComposerStateFor(originKey) { cur ->
                cur.copy(attachments = (cur.attachments + loaded).take(8))
            }
            val webpCount = loaded.count { it.mimeType.equals("image/webp", ignoreCase = true) }
            val filesApiCount = loaded.count { it.data == null && !it.previewUri.isNullOrBlank() && it.size > INLINE_ATTACHMENT_MAX_BYTES }
            val baseToast = when {
                filesApiCount > 0 && loaded.size == 1 ->
                    "${loaded.first().name} siap diunggah via Files API saat dikirim"
                filesApiCount > 0 ->
                    "${loaded.size} lampiran ditambahkan ($filesApiCount via Files API)"
                webpCount == loaded.size ->
                    "$webpCount gambar dikonversi otomatis ke WebP"
                webpCount > 0 ->
                    "${loaded.size} lampiran ditambahkan ($webpCount dioptimalkan ke WebP)"
                else ->
                    "${loaded.size} lampiran ditambahkan"
            }
            val fullToast = if (failures.isNotEmpty()) {
                "$baseToast (${failures.size} file dilewati: ${failures.first().reason})"
            } else {
                baseToast
            }
            host.showToast(fullToast)
            val cfg = host.settings.value
            if (!cfg.demoMode && cfg.apiKey.isNotBlank()) {
                loaded.forEach { att ->
                    if (att.data.isNullOrBlank() && att.size > INLINE_ATTACHMENT_MAX_BYTES) return@forEach
                    launch {
                        val exact = geminiEngine.countAttachmentTokensExact(
                            model = targetModel,
                            attachment = att,
                            rawApiKeys = cfg.apiKey,
                            geminiBaseUrl = cfg.geminiBaseUrl,
                        )
                        if (exact != null) {
                            host.mutateComposerStateFor(originKey) { cur ->
                                cur.copy(
                                    attachments = cur.attachments.map { existing ->
                                        if (existing.id == att.id) existing.copy(tokenCount = exact, tokenExact = true) else existing
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return

        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val combinedText = listOf(subject, sharedText)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n\n")

        val uris = linkedSetOf<Uri>()
        if (action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { uri ->
                if (uri.scheme in setOf("content", "android.resource")) {
                    uris.add(uri)
                }
            }
        } else {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                .orEmpty()
                .forEach { uri ->
                    if (uri.scheme in setOf("content", "android.resource")) {
                        uris.add(uri)
                    }
                }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                val clipUri = clip.getItemAt(i).uri
                if (clipUri != null && clipUri.scheme in setOf("content", "android.resource")) {
                    uris.add(clipUri)
                }
            }
        }

        val originKey = host.currentSessionKey()
        if (combinedText.isNotBlank()) {
            host.mutateComposerStateFor(originKey) { cur ->
                val prev = cur.draft.trimEnd()
                cur.copy(draft = if (prev.isNotEmpty()) "$prev\n\n$combinedText" else combinedText)
            }
        }
        if (uris.isNotEmpty()) {
            addAttachmentsFromUris(uris.toList())
        } else if (combinedText.isNotBlank()) {
            host.showToast("Konten dibagikan dimasukkan ke Composer")
        }
        intent.action = Intent.ACTION_MAIN
    }

    private fun resolveAttachmentsDirectory(): File {
        val dir = StudioRepository.registeredAttachmentsDir
            ?: File(host.application.filesDir, "attachments")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun readAttachmentFromUri(uri: Uri): AttachmentLoadOutcome {
        val cr = host.application.contentResolver
        var fileName = "attachment"
        var reportedSize = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        fileName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: fileName
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val rawMime = cr.getType(uri)?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val ext = fileName.substringAfterLast('.', "").lowercase()

        val imageExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "gif")
        val videoExts = setOf("mp4", "webm", "mov", "mkv", "3gp", "3gpp", "m4v", "avi", "mpeg", "mpg")
        val audioExts = setOf("mp3", "wav", "ogg", "oga", "opus", "m4a", "aac", "flac", "amr", "weba")
        val textExts = setOf(
            "txt", "md", "ts", "tsx", "js", "jsx", "json", "py", "css",
            "html", "sql", "yaml", "yml", "sh", "csv", "xml", "kt", "java",
        )

        return when {
            rawMime.startsWith("image/") || ext in imageExts -> {
                if (reportedSize > MAX_IMAGE_SOURCE_BYTES) {
                    return AttachmentLoadOutcome.Failed("Gambar '$fileName' terlalu besar (maks 25 MB)")
                }
                val rawBytes = readBoundedBytes(cr, uri, MAX_IMAGE_SOURCE_BYTES)
                    ?: return AttachmentLoadOutcome.Failed("Gambar '$fileName' gagal dibaca atau terlalu besar")
                if (rawBytes.isEmpty()) return AttachmentLoadOutcome.Failed("Gambar '$fileName' kosong")
                val resolvedMime = if (rawMime.startsWith("image/")) rawMime else "image/jpeg"
                val compressed = StudioImageCompressor.compressImageBytesToWebp(
                    rawBytes = rawBytes,
                    sourceMime = resolvedMime,
                    maxLongestSidePx = 1600,
                    maxTargetBytes = 900_000,
                )
                val baseName = fileName.substringBeforeLast('.').ifBlank { "image" }
                val finalBytes: ByteArray
                val finalMime: String
                val finalName: String
                val w: Int
                val h: Int
                val b64: String
                if (compressed != null) {
                    if (compressed.bytes.size > MAX_IMAGE_FINAL_BYTES) {
                        return AttachmentLoadOutcome.Failed("Gambar '$fileName' tetap > 3.5 MB setelah kompresi")
                    }
                    finalBytes = compressed.bytes
                    finalMime = compressed.mimeType
                    finalName = if (compressed.mimeType == "image/webp") "$baseName.webp" else fileName
                    w = compressed.width
                    h = compressed.height
                    b64 = compressed.base64
                } else {
                    if (rawBytes.size > MAX_IMAGE_FINAL_BYTES) {
                        return AttachmentLoadOutcome.Failed("Gambar '$fileName' gagal dikompresi ke bawah 3.5 MB")
                    }
                    finalBytes = rawBytes
                    finalMime = resolvedMime
                    finalName = fileName
                    w = 0
                    h = 0
                    b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
                }
                AttachmentLoadOutcome.Loaded(
                    Attachment(
                        id = StudioFormatUtils.generateId(),
                        kind = "image",
                        name = finalName,
                        mimeType = finalMime,
                        size = finalBytes.size.toLong(),
                        data = b64,
                        tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal(
                            "image",
                            finalBytes.size.toLong(),
                            width = w,
                            height = h,
                        ),
                    ),
                )
            }

            rawMime.startsWith("video/") || ext in videoExts -> {
                val resolvedMime = resolveVideoMime(rawMime, ext)
                loadHybridMediaAttachment(
                    uri = uri,
                    kind = "video",
                    fileName = fileName,
                    ext = ext.ifBlank { "mp4" },
                    mimeType = resolvedMime,
                    reportedSize = reportedSize,
                )
            }

            rawMime.startsWith("audio/") || rawMime == "application/ogg" || ext in audioExts -> {
                val resolvedMime = resolveAudioMime(rawMime, ext)
                loadHybridMediaAttachment(
                    uri = uri,
                    kind = "audio",
                    fileName = fileName,
                    ext = ext.ifBlank { "mp3" },
                    mimeType = resolvedMime,
                    reportedSize = reportedSize,
                )
            }

            rawMime == "application/pdf" || ext == "pdf" -> {
                loadHybridMediaAttachment(
                    uri = uri,
                    kind = "pdf",
                    fileName = fileName,
                    ext = "pdf",
                    mimeType = "application/pdf",
                    reportedSize = reportedSize,
                )
            }

            rawMime.startsWith("text/") || rawMime == "application/json" || ext in textExts -> {
                val textBytes = readTextHeadBytes(cr, uri, MAX_TEXT_READ_BYTES)
                    ?: return AttachmentLoadOutcome.Failed("File teks '$fileName' gagal dibaca")
                val txt = String(textBytes, StandardCharsets.UTF_8).take(120_000)
                val resolvedMime = when {
                    rawMime.startsWith("text/") || rawMime == "application/json" -> rawMime
                    else -> "text/plain"
                }
                AttachmentLoadOutcome.Loaded(
                    Attachment(
                        id = StudioFormatUtils.generateId(),
                        kind = "text",
                        name = fileName,
                        mimeType = resolvedMime,
                        size = txt.length.toLong(),
                        textContent = txt,
                        tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal(
                            "text",
                            txt.length.toLong(),
                            textContent = txt,
                        ),
                    ),
                )
            }

            else -> AttachmentLoadOutcome.Failed("Format '$fileName' (${rawMime.ifBlank { ext }}) tidak didukung")
        }
    }

    private fun resolveVideoMime(rawMime: String, ext: String): String {
        if (rawMime.startsWith("video/")) return rawMime
        return when (ext) {
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "3gp", "3gpp" -> "video/3gpp"
            "avi" -> "video/x-msvideo"
            "mpeg", "mpg" -> "video/mpeg"
            else -> "video/mp4"
        }
    }

    private fun resolveAudioMime(rawMime: String, ext: String): String {
        if (rawMime.startsWith("audio/")) return rawMime
        if (rawMime == "application/ogg") return "audio/ogg"
        return when (ext) {
            "wav" -> "audio/wav"
            "ogg", "oga", "opus" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "amr" -> "audio/amr"
            "weba" -> "audio/webm"
            else -> "audio/mpeg"
        }
    }

    private fun readBoundedBytes(
        cr: android.content.ContentResolver,
        uri: Uri,
        maxBytes: Long,
    ): ByteArray? = runCatching {
        cr.openInputStream(uri)?.use { input ->
            val buf = ByteArray(STREAM_BUFFER_BYTES)
            val out = ByteArrayOutputStream()
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    private fun readTextHeadBytes(
        cr: android.content.ContentResolver,
        uri: Uri,
        maxBytes: Int,
    ): ByteArray? = runCatching {
        cr.openInputStream(uri)?.use { input ->
            val buf = ByteArray(STREAM_BUFFER_BYTES)
            val out = ByteArrayOutputStream()
            var remaining = maxBytes
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n < 0) break
                out.write(buf, 0, n)
                remaining -= n
            }
            out.toByteArray()
        }
    }.getOrNull()

    private fun loadHybridMediaAttachment(
        uri: Uri,
        kind: String,
        fileName: String,
        ext: String,
        mimeType: String,
        reportedSize: Long,
    ): AttachmentLoadOutcome {
        val maxMb = FILES_API_ATTACHMENT_MAX_BYTES / (1024 * 1024)
        if (reportedSize > FILES_API_ATTACHMENT_MAX_BYTES) {
            val sizeMb = reportedSize / (1024.0 * 1024.0)
            return AttachmentLoadOutcome.Failed(
                "'$fileName' (${String.format(java.util.Locale.US, "%.1f", sizeMb)} MB) melebihi batas $maxMb MB",
            )
        }
        val cr = host.application.contentResolver
        val attId = StudioFormatUtils.generateId()
        val safeExt = ext.takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "bin"

        var targetFile: File? = null
        var diskStream: FileOutputStream? = null
        var memBuffer: ByteArrayOutputStream? = if (reportedSize > INLINE_ATTACHMENT_MAX_BYTES) {
            null
        } else {
            ByteArrayOutputStream()
        }

        fun openDiskSpill(): FileOutputStream {
            val dir = resolveAttachmentsDirectory()
            val f = File(dir, "${StudioRepository.safeStorageId(attId)}.$safeExt")
            targetFile = f
            return FileOutputStream(f)
        }

        return try {
            val input: InputStream = cr.openInputStream(uri)
                ?: return AttachmentLoadOutcome.Failed("Tidak dapat membuka '$fileName'")
            var totalBytes = 0L
            input.use { stream ->
                val buf = ByteArray(STREAM_BUFFER_BYTES)
                if (memBuffer == null) {
                    diskStream = openDiskSpill()
                }
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    totalBytes += read
                    if (totalBytes > FILES_API_ATTACHMENT_MAX_BYTES) {
                        runCatching { diskStream?.close() }
                        runCatching { targetFile?.delete() }
                        return AttachmentLoadOutcome.Failed("'$fileName' melebihi batas maksimal $maxMb MB")
                    }
                    val activeDisk = diskStream
                    if (activeDisk != null) {
                        activeDisk.write(buf, 0, read)
                    } else {
                        val activeMem = memBuffer!!
                        if (totalBytes > INLINE_ATTACHMENT_MAX_BYTES) {
                            val newDisk = openDiskSpill()
                            diskStream = newDisk
                            val accumulated = activeMem.toByteArray()
                            memBuffer = null
                            if (accumulated.isNotEmpty()) {
                                newDisk.write(accumulated)
                            }
                            newDisk.write(buf, 0, read)
                        } else {
                            activeMem.write(buf, 0, read)
                        }
                    }
                }
                diskStream?.flush()
            }
            runCatching { diskStream?.close() }
            diskStream = null

            if (totalBytes <= 0L) {
                runCatching { targetFile?.delete() }
                return AttachmentLoadOutcome.Failed("'$fileName' kosong atau 0 byte")
            }

            val savedDiskFile = targetFile
            if (savedDiskFile != null) {
                AttachmentLoadOutcome.Loaded(
                    Attachment(
                        id = attId,
                        kind = kind,
                        name = fileName,
                        mimeType = mimeType,
                        size = totalBytes,
                        data = null,
                        previewUri = savedDiskFile.absolutePath,
                        tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal(kind, totalBytes),
                        tokenExact = false,
                    ),
                )
            } else {
                val inlineBytes = memBuffer!!.toByteArray()
                AttachmentLoadOutcome.Loaded(
                    Attachment(
                        id = attId,
                        kind = kind,
                        name = fileName,
                        mimeType = mimeType,
                        size = inlineBytes.size.toLong(),
                        data = Base64.encodeToString(inlineBytes, Base64.NO_WRAP),
                        tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal(kind, inlineBytes.size.toLong()),
                    ),
                )
            }
        } catch (t: Throwable) {
            runCatching { diskStream?.close() }
            runCatching { targetFile?.delete() }
            AttachmentLoadOutcome.Failed("Gagal memuat '$fileName': ${t.message ?: "akses ditolak"}")
        }
    }

    fun release() {
        recordingTimerJob?.cancel()
        wavRecorder.cancel()
        speechHelper.stop()
        ttsController.shutdown()
    }
}
