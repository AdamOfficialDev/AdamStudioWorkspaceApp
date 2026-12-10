package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.IntentCompat
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.domain.StudioFormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlin.math.max

internal fun StudioViewModel.enhanceDraftPromptImpl() {
    if (_isEnhancingPrompt.value) return
    val raw = _composerDraft.value.trim()
    if (raw.length < 3) {
        showToast("Tulis minimal beberapa kata sebelum Enhance")
        return
    }
    _previousDraftBeforeEnhance.value = _composerDraft.value
    _isEnhancingPrompt.value = true
    viewModelScope.launch {
        val res = geminiEngine.enhancePrompt(
            draft = raw,
            rawApiKeys = settings.value.apiKey,
            model = activeConversation.value?.model ?: activeModelId.value,
            demoMode = settings.value.demoMode,
            geminiBaseUrl = settings.value.geminiBaseUrl,
        )
        _isEnhancingPrompt.value = false
        res.onSuccess { enhanced ->
            _composerDraft.value = enhanced
            showToast("Prompt disempurnakan oleh AI")
        }.onFailure { err ->
            showToast(err.message ?: "Gagal menyempurnakan prompt")
        }
    }
}

internal fun StudioViewModel.toggleSpeechRecordingImpl() {
    if (_isRecordingAudio.value) {
        stopAndProcessRecording()
        return
    }
    if (_isTranscribing.value) return
    val useAi = settings.value.sttMode == SttMode.AI && settings.value.apiKey.isNotBlank()
    if (useAi) {
        val ok = wavRecorder.start()
        if (!ok) {
            showToast("Gagal mengakses mikrofon perangkat")
            return
        }
        usingAndroidRecognizer = false
        _isRecordingAudio.value = true
        startRecordingTimer()
    } else {
        if (!speechHelper.isAvailable()) {
            showToast("SpeechRecognizer tidak tersedia. Gunakan mode Gemini AI Audio di Settings.")
            return
        }
        usingAndroidRecognizer = true
        _isRecordingAudio.value = true
        startRecordingTimer()
        speechHelper.startListening(
            onResult = { text ->
                _isRecordingAudio.value = false
                recordingTimerJob?.cancel()
                _composerDraft.value = if (_composerDraft.value.isBlank()) text else "${_composerDraft.value.trimEnd()} $text"
            },
            onError = { err ->
                _isRecordingAudio.value = false
                recordingTimerJob?.cancel()
                showToast(err)
            },
        )
    }
}

internal fun StudioViewModel.cancelRecordingImpl() {
    recordingTimerJob?.cancel()
    _isRecordingAudio.value = false
    _recordingSeconds.value = 0
    if (usingAndroidRecognizer) {
        speechHelper.stop()
    } else {
        wavRecorder.cancel()
    }
}

internal fun StudioViewModel.startRecordingTimer() {
    recordingTimerJob?.cancel()
    _recordingSeconds.value = 0
    recordingTimerJob = viewModelScope.launch {
        while (_isRecordingAudio.value) {
            delay(1000)
            _recordingSeconds.value += 1
        }
    }
}

internal fun StudioViewModel.stopAndProcessRecording() {
    recordingTimerJob?.cancel()
    _isRecordingAudio.value = false
    if (usingAndroidRecognizer) {
        speechHelper.stop()
        return
    }
    val wavBytes = wavRecorder.stopAndEncodeWav()
    if (wavBytes.size < 1200) {
        showToast("Rekaman suara terlalu singkat")
        return
    }
    _isTranscribing.value = true
    _transcribeStatus.value = "Mentranskrip WAV via Gemini AI…"
    viewModelScope.launch {
        val res = geminiEngine.transcribeWavAudio(
            wavBytes = wavBytes,
            rawApiKeys = settings.value.apiKey,
            model = activeModelId.value,
            geminiBaseUrl = settings.value.geminiBaseUrl,
        )
        _isTranscribing.value = false
        _transcribeStatus.value = ""
        res.onSuccess { text ->
            _composerDraft.value = if (_composerDraft.value.isBlank()) text else "${_composerDraft.value.trimEnd()} $text"
        }.onFailure { err ->
            showToast(err.message ?: "Transkripsi AI Audio gagal")
        }
    }
}

internal fun StudioViewModel.addAttachmentsFromUrisImpl(uris: List<Uri>) {
    if (uris.isEmpty()) return
    viewModelScope.launch {
        val loaded = withContext(Dispatchers.IO) {
            uris.take(6).mapNotNull { readAttachmentFromUri(it) }
        }
        if (loaded.isEmpty()) {
            showToast("File tidak dapat dibaca atau melewati batas ukuran aman")
            return@launch
        }
        _composerAttachments.value = (_composerAttachments.value + loaded).take(8)
        val webpCount = loaded.count { it.mimeType.equals("image/webp", ignoreCase = true) }
        val toastText = when {
            webpCount == loaded.size -> "$webpCount gambar dikonversi otomatis ke WebP"
            webpCount > 0 -> "${loaded.size} lampiran ditambahkan ($webpCount dioptimalkan ke WebP)"
            else -> "${loaded.size} lampiran ditambahkan"
        }
        showToast(toastText)
        if (!settings.value.demoMode && settings.value.apiKey.isNotBlank()) {
            loaded.forEach { att ->
                launch {
                    val exact = geminiEngine.countAttachmentTokensExact(
                        model = activeConversation.value?.model ?: activeModelId.value,
                        attachment = att,
                        rawApiKeys = settings.value.apiKey,
                        geminiBaseUrl = settings.value.geminiBaseUrl,
                    )
                    if (exact != null) {
                        _composerAttachments.value = _composerAttachments.value.map { cur ->
                            if (cur.id == att.id) cur.copy(tokenCount = exact, tokenExact = true) else cur
                        }
                    }
                }
            }
        }
    }
}

internal fun StudioViewModel.handleIncomingShareIntentImpl(intent: Intent?) {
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

    if (combinedText.isNotBlank()) {
        val prev = _composerDraft.value.trimEnd()
        _composerDraft.value = if (prev.isNotEmpty()) "$prev\n\n$combinedText" else combinedText
    }
    if (uris.isNotEmpty()) {
        addAttachmentsFromUris(uris.toList())
    } else if (combinedText.isNotBlank()) {
        showToast("Konten dibagikan dimasukkan ke Composer")
    }
    intent.action = Intent.ACTION_MAIN
}

internal fun StudioViewModel.readAttachmentFromUri(uri: Uri): Attachment? {
    val cr = getApplication<Application>().contentResolver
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
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            var sampleSize = 1
            val longestBounds = max(bounds.outWidth, bounds.outHeight)
            if (longestBounds > 1600) {
                while ((longestBounds / (sampleSize * 2)) >= 1200) {
                    sampleSize *= 2
                }
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            val (finalBytes, finalMime, finalName, w, h) = if (decoded != null) {
                val maxDim = max(decoded.width, decoded.height)
                val bmp = if (maxDim > 1600) {
                    val scale = 1600f / maxDim
                    Bitmap.createScaledBitmap(
                        decoded,
                        max(1, (decoded.width * scale).toInt()),
                        max(1, (decoded.height * scale).toInt()),
                        true,
                    )
                } else {
                    decoded
                }
                val webpFormat = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                var encodedWebp = ByteArray(0)
                for (quality in intArrayOf(82, 68, 54)) {
                    val baos = ByteArrayOutputStream()
                    bmp.compress(webpFormat, quality, baos)
                    encodedWebp = baos.toByteArray()
                    if (encodedWebp.size <= 900_000) break
                }
                val outWidth = bmp.width
                val outHeight = bmp.height
                if (bmp !== decoded) bmp.recycle()
                decoded.recycle()

                val baseName = fileName.substringBeforeLast('.').ifBlank { "image" }
                if (encodedWebp.isNotEmpty() && (encodedWebp.size <= rawBytes.size || !mime.equals("image/webp", ignoreCase = true))) {
                    FiveTuple(encodedWebp, "image/webp", "$baseName.webp", outWidth, outHeight)
                } else {
                    FiveTuple(rawBytes, if (mime.startsWith("image/")) mime else "image/webp", fileName, outWidth, outHeight)
                }
            } else {
                FiveTuple(rawBytes, mime, fileName, 0, 0)
            }
            if (finalBytes.size > 3_500_000) return null
            Attachment(
                id = StudioFormatUtils.generateId(),
                kind = "image",
                name = finalName,
                mimeType = finalMime,
                size = finalBytes.size.toLong(),
                data = Base64.encodeToString(finalBytes, Base64.NO_WRAP),
                tokenCount = StudioFormatUtils.estimateAttachmentTokensLocal("image", finalBytes.size.toLong(), width = w, height = h),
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

private data class FiveTuple<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E,
)
