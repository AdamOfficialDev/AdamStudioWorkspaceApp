package com.adamstudio.workspace.ui.viewmodel.coordinators

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.IntentCompat
import com.adamstudio.workspace.audio.AndroidSpeechHelper
import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.audio.WavAudioRecorder
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.StudioImageCompressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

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
            val loaded = withContext(Dispatchers.IO) {
                uris.take(6).mapNotNull { readAttachmentFromUri(it) }
            }
            if (loaded.isEmpty()) {
                host.showToast("File tidak dapat dibaca atau melewati batas ukuran aman")
                return@launch
            }
            host.mutateComposerStateFor(originKey) { cur ->
                cur.copy(attachments = (cur.attachments + loaded).take(8))
            }
            val webpCount = loaded.count { it.mimeType.equals("image/webp", ignoreCase = true) }
            val toastText = when {
                webpCount == loaded.size -> "$webpCount gambar dikonversi otomatis ke WebP"
                webpCount > 0 -> "${loaded.size} lampiran ditambahkan ($webpCount dioptimalkan ke WebP)"
                else -> "${loaded.size} lampiran ditambahkan"
            }
            host.showToast(toastText)
            val cfg = host.settings.value
            if (!cfg.demoMode && cfg.apiKey.isNotBlank()) {
                loaded.forEach { att ->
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

    private fun readAttachmentFromUri(uri: Uri): Attachment? {
        val cr = host.application.contentResolver
        var fileName = "attachment"
        var size = 0L
        runCatching {
            cr.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val rawBytes = runCatching {
            cr.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        if (size == 0L) size = rawBytes.size.toLong()

        val textExts = setOf("txt", "md", "ts", "tsx", "js", "jsx", "json", "py", "css", "html", "sql", "yaml", "yml", "sh", "csv", "xml", "kt", "java")
        return when {
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif") -> {
                val compressed = StudioImageCompressor.compressImageBytesToWebp(
                    rawBytes = rawBytes,
                    sourceMime = mime,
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
                    if (compressed.bytes.size > 3_500_000) return null
                    finalBytes = compressed.bytes
                    finalMime = compressed.mimeType
                    finalName = if (compressed.mimeType == "image/webp") "$baseName.webp" else fileName
                    w = compressed.width
                    h = compressed.height
                    b64 = compressed.base64
                } else {
                    if (rawBytes.size > 3_500_000) return null
                    finalBytes = rawBytes
                    finalMime = mime
                    finalName = fileName
                    w = 0
                    h = 0
                    b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
                }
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
                )
            }
            mime.startsWith("video/") || ext in setOf("mp4", "webm", "mov") -> {
                if (rawBytes.size > 3_200_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "video",
                    name = fileName,
                    mimeType = if (mime.startsWith("video/")) mime else "video/mp4",
                    size = rawBytes.size.toLong(),
                    data = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("video", rawBytes.size.toLong()),
                )
            }
            mime.startsWith("audio/") || ext in setOf("mp3", "wav", "ogg", "m4a") -> {
                if (rawBytes.size > 3_200_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "audio",
                    name = fileName,
                    mimeType = if (mime.startsWith("audio/")) mime else "audio/mpeg",
                    size = rawBytes.size.toLong(),
                    data = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("audio", rawBytes.size.toLong()),
                )
            }
            mime == "application/pdf" || ext == "pdf" -> {
                if (rawBytes.size > 3_200_000) return null
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "pdf",
                    name = fileName,
                    mimeType = "application/pdf",
                    size = rawBytes.size.toLong(),
                    data = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("pdf", rawBytes.size.toLong()),
                )
            }
            mime.startsWith("text/") || ext in textExts -> {
                val txt = String(rawBytes, StandardCharsets.UTF_8).take(120_000)
                Attachment(
                    id = StudioFormatUtils.generateId(),
                    kind = "text",
                    name = fileName,
                    mimeType = if (mime.startsWith("text/")) mime else "text/plain",
                    size = txt.length.toLong(),
                    textContent = txt,
                    tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("text", txt.length.toLong(), textContent = txt),
                )
            }
            else -> null
        }
    }

    fun release() {
        recordingTimerJob?.cancel()
        wavRecorder.cancel()
        speechHelper.stop()
        ttsController.shutdown()
    }
}
