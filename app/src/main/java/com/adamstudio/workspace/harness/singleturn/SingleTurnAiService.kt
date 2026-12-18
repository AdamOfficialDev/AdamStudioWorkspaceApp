package com.adamstudio.workspace.harness.singleturn

import android.util.Base64
import com.adamstudio.workspace.audio.TranscriptNormalizer
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.data.remote.suspendRunCatching
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.transport.INLINE_ATTACHMENT_MAX_BYTES
import com.adamstudio.workspace.harness.transport.extractGeminiErrorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

internal object SingleTurnAiService {

    suspend fun countAttachmentTokensExact(
        runtime: HarnessRuntime,
        model: String,
        attachment: Attachment,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Int? = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext null
        val parts = JSONArray()
        if (attachment.kind == "text" && !attachment.textContent.isNullOrBlank()) {
            parts.put(JSONObject().put("text", attachment.textContent))
        } else if (attachment.mimeType.isNotBlank()) {
            if (attachment.data.isNullOrBlank() && attachment.size > INLINE_ATTACHMENT_MAX_BYTES) {
                return@withContext null
            }
            val b64 = attachment.data?.takeIf { it.isNotBlank() } ?: StudioRepository.readAttachmentBase64(attachment)
            if (b64.isNullOrBlank()) return@withContext null
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", attachment.mimeType).put("data", b64),
                ),
            )
        } else {
            return@withContext null
        }

        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val url = "$baseUrl/v1beta/models/${URLEncoder.encode(model, "UTF-8")}:countTokens"
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts))).toString()
        for (key in keys.take(3)) {
            val req = Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", key)
                .post(body.toRequestBody(runtime.mediaJson))
                .build()
            val hit = suspendRunCatching {
                runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                    if (resp.isSuccessful) {
                        val obj = JSONObject(resp.body?.string().orEmpty())
                        if (obj.has("totalTokens")) obj.optInt("totalTokens") else null
                    } else {
                        null
                    }
                }
            }.getOrNull()
            if (hit != null) return@withContext hit
        }
        null
    }

    suspend fun generateSingleTurnText(
        runtime: HarnessRuntime,
        prompt: String,
        preferredModel: String,
        rawApiKeys: String,
        maxTokens: Int = 2048,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val primaryModel = ModelCatalog.normalizeModelIdInput(preferredModel).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val models = listOf(primaryModel)
        var lastErr = "Gagal memanggil Gemini."
        for (m in models) {
            val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            for (cand in candidates) {
                val payload = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toString().toRequestBody(runtime.mediaJson))
                    .build()
                val foundText = suspendRunCatching {
                    runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                                ?.optJSONObject("content")?.optJSONArray("parts")
                            val sb = StringBuilder()
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val p = parts.optJSONObject(i) ?: continue
                                    if (!p.optBoolean("thought", false)) sb.append(p.optString("text"))
                                }
                            }
                            sb.toString().trim().takeIf { it.isNotEmpty() }
                        } else {
                            lastErr = extractGeminiErrorMessage(raw, resp.code)
                            null
                        }
                    }
                }.onFailure { lastErr = it.message ?: lastErr }.getOrNull()
                if (foundText != null) return@withContext Result.success(foundText)
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }

    suspend fun enhancePrompt(
        runtime: HarnessRuntime,
        draft: String,
        rawApiKeys: String,
        model: String,
        demoMode: Boolean = false,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> {
        val clean = draft.trim()
        if (clean.length < 3) return Result.failure(IllegalArgumentException("Tulis minimal beberapa kata terlebih dahulu."))
        if (demoMode) {
            val enhanced = """
Buat solusi yang lengkap, modern, dan siap produksi untuk permintaan berikut: "$clean".

Kebutuhan Utama:
1. Arsitektur modular & clean code tanpa placeholder atau bagian yang dipotong.
2. Desain antarmuka kontras tinggi, responsif di mobile hingga desktop, dengan hirarki visual yang rapi.
3. Sertakan validasi edge-case, error handling yang jelas, serta ringkasan verifikasi akhir.
""".trimIndent()
            return Result.success(enhanced)
        }
        val metaPrompt = """
Kamu adalah Prompt Engineer kelas Principal. Ubah draf prompt user di bawah menjadi prompt yang sangat jelas, terstruktur, spesifik, dan siap menghasilkan output engineering/desain kelas flagship dari AI.
Aturan:
- Pertahankan bahasa asli user (Indonesia atau Inggris).
- Kembalikan HANYA teks prompt hasil perbaikan tanpa kata pengantar, tanpa tanda kutip pembungkus, dan tanpa penjelasan tambahan.

Draf Prompt User:
$clean
""".trimIndent()
        return generateSingleTurnText(runtime, metaPrompt, model, rawApiKeys, maxTokens = 1024, geminiBaseUrl = geminiBaseUrl)
    }

    suspend fun generateCommitMessage(
        runtime: HarnessRuntime,
        owner: String,
        repo: String,
        branch: String,
        addedPaths: List<String>,
        modifiedPaths: List<String>,
        deletedPaths: List<String>,
        detailMode: Boolean,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> {
        val prompt = """
Buatkan pesan commit Conventional Commits yang akurat untuk repository $owner/$repo (branch $branch).
Mode: ${if (detailMode) "Detail (1 baris judul + bullet point singkat perubahan utama)" else "Singkat (1 baris judul Conventional Commit saja, <= 72 karakter)"}.
File ditambahkan: ${addedPaths.take(15).joinToString(", ").ifBlank { "-" }}
File diubah: ${modifiedPaths.take(15).joinToString(", ").ifBlank { "-" }}
File dihapus: ${deletedPaths.take(10).joinToString(", ").ifBlank { "-" }}
Kembalikan hanya pesan commit-nya tanpa markdown fence.
""".trimIndent()
        return generateSingleTurnText(runtime, prompt, model, rawApiKeys, maxTokens = 320, geminiBaseUrl = geminiBaseUrl)
    }

    suspend fun transcribeWavAudio(
        runtime: HarnessRuntime,
        wavBytes: ByteArray,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val primaryModel = ModelCatalog.normalizeModelIdInput(model).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val fallbackModels = listOf(primaryModel)
        val parts = JSONArray()
            .put(JSONObject().put("text", "Transkripkan rekaman suara berikut secara akurat dalam bahasa Indonesia atau Inggris sesuai ucapan. Kembalikan HANYA teks transkrip tanpa tanda kutip atau komentar."))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", b64)))
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 2048))
            .toString()

        for (m in fallbackModels) {
            val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            for (cand in candidates.take(2)) {
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toRequestBody(runtime.mediaJson))
                    .build()
                val transcript = suspendRunCatching {
                    runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                        if (resp.isSuccessful) {
                            val json = JSONObject(resp.body?.string().orEmpty())
                            val resParts = json.optJSONArray("candidates")?.optJSONObject(0)
                                ?.optJSONObject("content")?.optJSONArray("parts")
                            val raw = buildString {
                                if (resParts != null) {
                                    for (i in 0 until resParts.length()) {
                                        val p = resParts.optJSONObject(i) ?: continue
                                        if (!p.optBoolean("thought", false)) append(p.optString("text"))
                                    }
                                }
                            }
                            if (raw.isNotBlank()) TranscriptNormalizer.normalize(raw) else null
                        } else {
                            null
                        }
                    }
                }.getOrNull()
                if (transcript != null) return@withContext Result.success(transcript)
            }
        }
        Result.failure(IllegalStateException("Transkripsi AI Audio gagal. Pastikan API Key valid."))
    }

    suspend fun generateVoiceoverWav(
        runtime: HarnessRuntime,
        scriptText: String,
        voiceName: String = "Kore",
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<Pair<ByteArray, String>> = withContext(Dispatchers.IO) {
        val cleanScript = scriptText.trim()
        if (cleanScript.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Teks skrip voiceover kosong."))
        }
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("API Key Gemini belum diisi."))
        }
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val safeVoice = voiceName.trim().ifBlank { "Kore" }
        val ttsModels = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-2.5-pro-preview-tts",
        )
        val payload = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", cleanScript.take(1800)))),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", safeVoice),
                            ),
                        ),
                    ),
            )
            .toString()

        var lastErr = "Gemini TTS tidak mengembalikan audio."
        for (m in ttsModels) {
            val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            for (cand in candidates.take(2)) {
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toRequestBody(runtime.mediaJson))
                    .build()
                val out = suspendRunCatching {
                    runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            lastErr = extractGeminiErrorMessage(raw, resp.code)
                            return@executeCancellable null
                        }
                        val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                            ?: return@executeCancellable null
                        for (i in 0 until parts.length()) {
                            val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                            val mime = inline.optString("mimeType").trim()
                            val dataB64 = inline.optString("data").trim()
                            if (dataB64.isBlank()) continue
                            val rawBytes = Base64.decode(dataB64, Base64.DEFAULT)
                            if (rawBytes.isEmpty()) continue
                            val isPcm = mime.contains("L16", ignoreCase = true) || mime.contains("pcm", ignoreCase = true)
                            val wavBytes = if (isPcm) {
                                val rateMatch = Regex("""rate=(\d+)""").find(mime)?.groupValues?.getOrNull(1)?.toIntOrNull()
                                    ?: 24_000
                                RemotionAudioGenerator.wrapRawL16PcmToWav(
                                    rawPcmBytes = rawBytes,
                                    sampleRate = rateMatch.coerceIn(8000, 48000),
                                )
                            } else {
                                rawBytes
                            }
                            val outMime = if (!isPcm && mime.startsWith("audio/", ignoreCase = true)) {
                                mime.substringBefore(';').trim()
                            } else {
                                "audio/wav"
                            }
                            return@executeCancellable wavBytes to outMime
                        }
                        null
                    }
                }.onFailure { lastErr = it.message ?: lastErr }.getOrNull()
                if (out != null) return@withContext Result.success(out)
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }

    suspend fun compactContextIncremental(
        runtime: HarnessRuntime,
        messagesToCompact: List<ChatMessage>,
        existingSummary: String?,
        model: String,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        onProgress: (String) -> Unit,
    ): Result<String> {
        val chunks = ContextManagerEngine.buildCompactionChunks(messagesToCompact)
        if (chunks.isEmpty()) {
            val prev = existingSummary?.trim().orEmpty()
            return if (prev.isNotEmpty()) Result.success(prev) else Result.failure(IllegalStateException("Tidak ada pesan lama untuk dirangkum."))
        }
        var runningSummary = existingSummary?.trim().orEmpty()
        for (i in chunks.indices) {
            onProgress(
                if (runningSummary.isNotBlank()) "Memperbarui Rolling Memory (${i + 1}/${chunks.size})…"
                else "Meringkas riwayat bagian ${i + 1}/${chunks.size}…",
            )
            val prompt = if (runningSummary.isNotBlank()) {
                """
Kamu adalah sistem Incremental Rolling Memory Merger untuk Adam Studio.
Gabungkan MEMORI INTI SEBELUMNYA dengan POTONGAN PERCAKAPAN BARU menjadi SATU dokumen memori terpadu yang ringkas dan zero-duplikasi.
Pertahankan aturan UI/UX, tech stack, nama file/path, API endpoint, keputusan arsitektur, dan status bug. Jangan salin kode panjang.
--- MEMORI INTI SEBELUMNYA ---
$runningSummary
--- POTONGAN PERCAKAPAN BARU (${i + 1}/${chunks.size}) ---
${chunks[i]}
""".trimIndent()
            } else {
                """
Kamu adalah sistem Lossless Technical Context Compactor.
Rangkum riwayat percakapan berikut agar sesi AI dapat dilanjutkan tanpa kehilangan detail permintaan, UI/UX, tech stack, nama file, API, keputusan arsitektur, dan bug.
--- BAGIAN ${i + 1}/${chunks.size} ---
${chunks[i]}
""".trimIndent()
            }
            val res = generateSingleTurnText(runtime, prompt, model, rawApiKeys, maxTokens = 8192, geminiBaseUrl = geminiBaseUrl)
            if (res.isFailure) return res
            runningSummary = res.getOrThrow()
        }
        return Result.success(runningSummary)
    }

    suspend fun generateRasterImage(
        runtime: HarnessRuntime,
        prompt: String,
        aspectRatio: String,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        preferredImageModel: String = "",
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val normalizedPreferred = ModelCatalog.normalizeModelIdInput(preferredImageModel)
        val isExplicitImageModel = normalizedPreferred.contains("image", ignoreCase = true) ||
            normalizedPreferred.contains("imagen", ignoreCase = true)
        val imageModels = buildList {
            if (isExplicitImageModel) add(normalizedPreferred)
            addAll(ModelCatalog.IMAGE_CAPABLE_FALLBACK_MODELS)
        }.distinct()
        var lastErr = "Model generator gambar tidak tersedia."
        for (m in imageModels) {
            val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            val isLegacy20Image = m.contains("2.0-flash", ignoreCase = true)
            for (cand in candidates.take(2)) {
                val genCfg = JSONObject()
                if (isLegacy20Image) {
                    genCfg.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                } else {
                    genCfg
                        .put("responseModalities", JSONArray().put("IMAGE"))
                        .put("imageConfig", JSONObject().put("aspectRatio", aspectRatio.ifBlank { "16:9" }))
                }
                val payload = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", prompt))),
                        ),
                    )
                    .put("generationConfig", genCfg)
                    .toString()
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toRequestBody(runtime.mediaJson))
                    .build()
                val imgPair = suspendRunCatching {
                    runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                                ?.optJSONObject("content")?.optJSONArray("parts")
                            var found: Pair<String, String>? = null
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                                    val mime = inline.optString("mimeType", "image/png")
                                    val data = inline.optString("data", "")
                                    if (data.isNotBlank() && mime.startsWith("image/", ignoreCase = true)) {
                                        found = mime to data
                                        break
                                    }
                                }
                            }
                            found
                        } else {
                            lastErr = extractGeminiErrorMessage(raw, resp.code)
                            null
                        }
                    }
                }.onFailure { lastErr = it.message ?: lastErr }.getOrNull()
                if (imgPair != null) return@withContext Result.success(imgPair)
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }
}
