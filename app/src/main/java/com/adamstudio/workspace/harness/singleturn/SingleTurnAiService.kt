package com.adamstudio.workspace.harness.singleturn

import android.util.Base64
import com.adamstudio.workspace.audio.TranscriptNormalizer
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.remote.WhisperWord
import com.adamstudio.workspace.data.remote.classifyGeminiKeyFailure
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.data.remote.suspendRunCatching
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.transport.INLINE_ATTACHMENT_MAX_BYTES
import com.adamstudio.workspace.harness.transport.extractGeminiErrorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

internal data class CaptionProofreadResult(
    val words: List<WhisperWord>,
    val correctionsApplied: Int,
    val note: String,
)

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
        inlineImageJpeg: ByteArray? = null,
        inlineImageMimeType: String = "image/jpeg",
        temperature: Double? = null,
        thinkingLevel: com.adamstudio.workspace.data.model.ThinkingLevel? = null,
        callTimeoutMs: Long? = null,
        maxKeyAttempts: Int? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val primaryModel = ModelCatalog.normalizeModelIdInput(preferredModel).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val models = listOf(primaryModel)
        val reqParts = JSONArray().put(JSONObject().put("text", prompt))
        if (inlineImageJpeg != null && inlineImageJpeg.isNotEmpty()) {
            val encoded = Base64.encodeToString(inlineImageJpeg, Base64.NO_WRAP)
            reqParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", inlineImageMimeType.ifBlank { "image/jpeg" })
                        .put("data", encoded),
                ),
            )
        }
        val genCfg = JSONObject().put("maxOutputTokens", maxTokens)
        if (temperature != null) genCfg.put("temperature", temperature)
        if (thinkingLevel != null) {
            val caps = ModelCatalog.getModelThinkingCapabilities(primaryModel)
            if (caps.supported) {
                val effectiveLevel = ModelCatalog.resolveValidThinkingLevel(primaryModel, thinkingLevel)
                val apiLevel = ModelCatalog.THINKING_LEVEL_META[effectiveLevel]?.apiValue ?: "MINIMAL"
                genCfg.put(
                    "thinkingConfig",
                    JSONObject()
                        .put("includeThoughts", false)
                        .put("thinkingLevel", apiLevel),
                )
            }
        }
        val client = if (callTimeoutMs != null && callTimeoutMs > 0L) {
            runtime.quickClient.newBuilder()
                .callTimeout(callTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(callTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .connectTimeout(callTimeoutMs.coerceAtMost(8_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
        } else {
            runtime.quickClient
        }
        var lastErr = "Gagal memanggil Gemini."
        for (m in models) {
            currentCoroutineContext().ensureActive()
            val allCandidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val candidates = if (maxKeyAttempts != null && maxKeyAttempts > 0) {
                allCandidates.take(maxKeyAttempts)
            } else {
                allCandidates
            }
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            for (cand in candidates) {
                currentCoroutineContext().ensureActive()
                val payload = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", reqParts)))
                    .put("generationConfig", genCfg)
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toString().toRequestBody(runtime.mediaJson))
                    .build()
                val foundText = suspendRunCatching {
                    client.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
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
        censorProfanity: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val primaryModel = ModelCatalog.normalizeModelIdInput(model).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val fallbackModels = listOf(primaryModel)
        val transcribePrompt = if (censorProfanity) {
            "Transkripkan rekaman suara berikut secara akurat dan utuh dalam bahasa Indonesia atau Inggris sesuai ucapan. " +
                "JANGAN menghapus kata atau menggantinya dengan [censored]/[sensor]. " +
                "Deteksi sendiri secara kontekstual (tanpa daftar kata kaku) bila ada kata kasar/umpatan dalam bahasa apa pun, " +
                "lalu TETAP tuliskan kata tersebut dengan sensor bintang sebagian HANYA 1 sampai 2 huruf bagian tengah diganti '*' " +
                "(contoh format: gob*ok atau go**ok), pertahankan huruf awal, huruf akhir, serta tanda bacanya, dan JANGAN menyensor seluruh huruf menjadi '***'. " +
                "Kembalikan HANYA teks transkrip tanpa tanda kutip atau komentar."
        } else {
            "Transkripkan rekaman suara berikut secara akurat dalam bahasa Indonesia atau Inggris sesuai ucapan. Kembalikan HANYA teks transkrip tanpa tanda kutip atau komentar."
        }
        val parts = JSONArray()
            .put(JSONObject().put("text", transcribePrompt))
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

    private val BRACKET_CENSOR_PLACEHOLDER_REGEX = Regex(
        """^\[+\s*(?:censored|sensor|redacted|bleep|profanity|explicit|[_*.\-\s]+)\s*]+$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Deterministically masks only 1–2 internal alphanumeric characters with '*' while
     * preserving outer letters, readability, and surrounding punctuation (zero hardcoded wordlists).
     */
    internal fun maskWordPartiallyPreservingPunctuation(token: String): String {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return trimmed
        val letterIndices = trimmed.indices.filter { trimmed[it].isLetterOrDigit() }
        if (trimmed.contains('*') && letterIndices.isNotEmpty()) return trimmed
        if (letterIndices.size < 2) return trimmed
        val chars = trimmed.toCharArray()
        when (letterIndices.size) {
            2, 3 -> chars[letterIndices[1]] = '*'
            4 -> chars[letterIndices[1]] = '*'
            5 -> chars[letterIndices[2]] = '*'
            else -> {
                val midRight = letterIndices.size / 2
                chars[letterIndices[midRight - 1]] = '*'
                chars[letterIndices[midRight]] = '*'
            }
        }
        return String(chars)
    }

    private fun extractAlnumOrStarCore(token: String): String {
        val start = token.indexOfFirst { it.isLetterOrDigit() || it == '*' }
        if (start < 0) return ""
        val end = token.indexOfLast { it.isLetterOrDigit() || it == '*' }
        return token.substring(start, end + 1)
    }

    private fun isOverCensoredMatchForOriginal(repl: String, orig: String): Boolean {
        if (orig.contains('*')) return false
        val origCore = extractAlnumOrStarCore(orig)
        val replCore = extractAlnumOrStarCore(repl)
        if (origCore.count { it.isLetterOrDigit() } < 2 || replCore.length != origCore.length) return false
        for (i in origCore.indices) {
            val rc = replCore[i]
            val oc = origCore[i]
            if (rc != '*' && !rc.equals(oc, ignoreCase = true)) return false
        }
        return true
    }

    private fun normalizePartialCensorToken(repl: String, orig: String): String {
        val cleanRepl = repl.trim()
        val cleanOrig = orig.trim()
        if (cleanRepl.isEmpty()) return ""
        val isPureStars = cleanRepl.contains('*') && cleanRepl.none { it.isLetterOrDigit() }
        val isBracketPlaceholder = BRACKET_CENSOR_PLACEHOLDER_REGEX.matches(cleanRepl)
        if (isPureStars || isBracketPlaceholder) {
            if (cleanOrig.any { it.isLetterOrDigit() }) {
                return maskWordPartiallyPreservingPunctuation(cleanOrig)
            }
            return cleanRepl
        }
        val starCount = cleanRepl.count { it == '*' }
        if (starCount >= 3 && isOverCensoredMatchForOriginal(cleanRepl, cleanOrig)) {
            return maskWordPartiallyPreservingPunctuation(cleanOrig)
        }
        return cleanRepl
    }

    /**
     * Prevents Gemini total-star erasure ("******") or placeholder censoring ("[censored]")
     * by converting flagged tokens into 1–2 asterisk partial masking when original text exists.
     */
    internal fun normalizePartialCensorReplacement(
        replacement: String,
        original: String,
    ): String {
        val cleanRepl = replacement.trim()
        val cleanOrig = original.trim()
        if (cleanRepl.isEmpty()) return ""
        if (cleanRepl.contains(' ') || cleanOrig.contains(' ')) {
            val replTokens = cleanRepl.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            val origTokens = cleanOrig.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (replTokens.size > 1 && replTokens.size == origTokens.size) {
                return replTokens.indices.joinToString(" ") { idx ->
                    normalizePartialCensorToken(replTokens[idx], origTokens[idx])
                }
            }
        }
        return normalizePartialCensorToken(cleanRepl, cleanOrig)
    }

    /**
     * Strictly applies indexed JSON caption corrections (`[{"i":0,"t":"..."}]`) onto Whisper
     * word cues while preserving original word-level timestamps and guarding against mass deletion.
     */
    fun applyCaptionProofreadPatches(
        words: List<WhisperWord>,
        rawJsonResponse: String,
        censorProfanity: Boolean = true,
    ): Pair<List<WhisperWord>, Int> {
        if (words.isEmpty() || rawJsonResponse.isBlank()) return words to 0
        val cleaned = rawJsonResponse
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val arrStart = cleaned.indexOf('[')
        val arrEnd = cleaned.lastIndexOf(']')
        if (arrStart < 0 || arrEnd <= arrStart) return words to 0
        val patchArr = runCatching { JSONArray(cleaned.substring(arrStart, arrEnd + 1)) }.getOrNull()
            ?: return words to 0

        val replacements = HashMap<Int, String>()
        var plannedDrops = 0
        for (k in 0 until patchArr.length()) {
            val obj = patchArr.optJSONObject(k) ?: continue
            if (!obj.has("i") || !obj.has("t")) continue
            val idx = obj.optInt("i", -1)
            if (idx !in words.indices) continue
            val rawNewText = obj.optString("t", "").trim()
            val newText = if (censorProfanity) {
                normalizePartialCensorReplacement(rawNewText, words[idx].text)
            } else {
                rawNewText
            }
            if (newText == words[idx].text.trim()) continue
            if (newText.isEmpty()) {
                plannedDrops += 1
            }
            replacements[idx] = newText
        }
        if (replacements.isEmpty()) return words to 0

        // Guard against accidental mass deletion (>25% of words wiped by a bad model output).
        val dropBudget = (words.size * 0.25).toInt().coerceAtLeast(1)
        val allowDrops = plannedDrops <= dropBudget
        var applied = 0
        val updated = ArrayList<WhisperWord>(words.size)
        for (idx in words.indices) {
            val orig = words[idx]
            val repl = replacements[idx]
            if (repl == null) {
                updated.add(orig)
            } else if (repl.isEmpty()) {
                if (allowDrops) {
                    applied += 1
                } else {
                    updated.add(orig)
                }
            } else {
                applied += 1
                updated.add(orig.copy(text = repl, confidence = maxOf(orig.confidence, 0.9)))
            }
        }
        return if (updated.isEmpty()) words to 0 else updated to applied
    }

    suspend fun proofreadWhisperCaptionsWithAudio(
        runtime: HarnessRuntime,
        mp3Base64: String,
        words: List<WhisperWord>,
        languageHint: String?,
        contextPrompt: String?,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        censorProfanity: Boolean = true,
    ): Result<CaptionProofreadResult> = withContext(Dispatchers.IO) {
        if (words.isEmpty()) {
            return@withContext Result.success(CaptionProofreadResult(words, 0, "Tidak ada kata untuk dikoreksi."))
        }
        if (words.size > 1200) {
            return@withContext Result.failure(IllegalStateException("Transkrip terlalu panjang (${words.size} kata) untuk koreksi AI sekali jalan."))
        }
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("API Key Gemini belum diisi untuk koreksi caption AI."))
        }
        val baseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(geminiBaseUrl)
        val primaryModel = ModelCatalog.normalizeModelIdInput(model).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val indexedJson = JSONArray().apply {
            for (i in words.indices) {
                val w = words[i]
                put(
                    JSONObject()
                        .put("i", i)
                        .put("t", w.text)
                        .put("s", Math.round(w.startSec * 100.0) / 100.0)
                        .put("e", Math.round(w.endSec * 100.0) / 100.0)
                        .put("c", Math.round(w.confidence * 100.0) / 100.0),
                )
            }
        }.toString()
        val langLabel = languageHint?.trim()?.takeIf { it.isNotEmpty() } ?: "deteksi otomatis (utamanya Indonesia/Inggris)"
        val ctxNote = contextPrompt?.trim()?.takeIf { it.isNotEmpty() }?.let { "\nKonteks tambahan/nama/topik: $it" }.orEmpty()
        val profanityRule = if (censorProfanity) {
            """
3. Tetap transkripkan dan/atau terjemahkan (bila konteks meminta terjemahan) seluruh ucapan secara utuh — DILARANG menghapus kata ("t": ""), melompati ucapan, atau mengganti kata dengan [censored]/[sensor]/[ __ ] hanya karena kata tersebut kasar/vulgar.
4. DETEKSI KATA KASAR OTOMATIS OLEH GEMINI (TANPA DAFTAR KAKU): Periksa secara kontekstual setiap kata pada audio maupun daftar Whisper apakah termasuk kata kasar, umpatan, makian, atau kata tidak pantas dalam bahasa apa pun (Indonesia, bahasa daerah/gaul, Inggris, dll. — termasuk pada hasil terjemahan). Untuk setiap kata kasar tersebut, wajib kembalikan patch dengan SENSOR BINTANG SEBAGIAN (HANYA 1 sampai 2 huruf bagian tengah diganti '*', contoh format: "gob*ok" atau "go**ok"), sambil mempertahankan huruf awal, huruf akhir, dan tanda baca aslinya. Jika Whisper menulis [ __ ] atau *** padahal audio mengucapkan kata kasar, dengarkan audio lalu perbaiki menjadi bentuk kata tersensor sebagian (1–2 '*'). DILARANG mengubah seluruh huruf menjadi bintang semua (***/******) dan DILARANG menyensor kata netral/biasa.
5. Gunakan "t": "" HANYA jika indeks tersebut jelas halusinasi/noise non-ucapan (mis. tawa/musik yang salah jadi kata).
6. JANGAN mengubah indeks yang sudah akurat dan aman.
7. Kembalikan HANYA JSON array berisi item yang perlu diubah: [{"i": <indeks>, "t": "<teks_koreksi>"}]. Jika semua sudah benar, kembalikan [].
            """.trimIndent()
        } else {
            """
3. Gunakan "t": "" HANYA jika indeks tersebut jelas halusinasi/noise non-ucapan (mis. tawa/musik yang salah jadi kata).
4. JANGAN mengubah indeks yang sudah akurat.
5. Kembalikan HANYA JSON array berisi item yang perlu diubah: [{"i": <indeks>, "t": "<teks_koreksi>"}]. Jika semua sudah benar, kembalikan [].
            """.trimIndent()
        }
        val instruction = """
Kamu adalah editor subtitle/caption profesional yang sangat teliti (terutama bahasa Indonesia santai/podcast, bahasa gaul seperti gua/lo/nih/dong/banget/gokil, istilah Inggris/code-switching, dan nama orang/brand).

Dengarkan AUDIO MP3 terlampir dengan saksama, lalu bandingkan dengan daftar kata Whisper berindeks di bawah (kolom: i=indeks, t=teks, s=mulai detik, e=selesai detik, c=confidence Whisper).
Bahasa utama: $langLabel$ctxNote

ATURAN KETAT:
1. Perbaiki HANYA kata yang salah dengar, salah eja, terpotong, salah tanda baca, atau salah bahasa dibanding ucapan asli di audio.
2. Pertahankan gaya bicara asli pembicara (jangan merubah bahasa santai/gaul menjadi bahasa baku).
$profanityRule

DAFTAR KATA WHISPER:
$indexedJson
""".trimIndent()

        val parts = JSONArray()
            .put(JSONObject().put("text", instruction))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/mp3").put("data", mp3Base64)))
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("maxOutputTokens", 4096)
                    .put("responseMimeType", "application/json"),
            )
            .toString()

        val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = primaryModel)
        val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(primaryModel, "UTF-8")}:generateContent"
        var lastErr = "Koreksi caption AI tidak merespons."
        for (cand in candidates.take(2)) {
            val req = Request.Builder()
                .url(endpoint)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", cand.key)
                .post(payload.toRequestBody(runtime.mediaJson))
                .build()
            val rawOut = suspendRunCatching {
                runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastErr = "HTTP ${resp.code}: ${extractGeminiErrorMessage(bodyStr, resp.code)}"
                        null
                    } else {
                        val json = JSONObject(bodyStr)
                        val resParts = json.optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                        buildString {
                            if (resParts != null) {
                                for (i in 0 until resParts.length()) {
                                    val p = resParts.optJSONObject(i) ?: continue
                                    if (!p.optBoolean("thought", false)) append(p.optString("text"))
                                }
                            }
                        }.trim().takeIf { it.isNotEmpty() }
                    }
                }
            }.getOrNull()
            if (rawOut != null) {
                val (patched, count) = applyCaptionProofreadPatches(
                    words = words,
                    rawJsonResponse = rawOut,
                    censorProfanity = censorProfanity,
                )
                return@withContext Result.success(
                    CaptionProofreadResult(
                        words = patched,
                        correctionsApplied = count,
                        note = if (count > 0) "Gemini audio mengoreksi $count kata sambil mempertahankan timestamp presisi." else "Tidak ada kata yang perlu dikoreksi Gemini audio.",
                    ),
                )
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }

    private fun buildEffectiveTtsStyle(deliveryStyle: String?, speechRate: Double?): String {
        val parts = mutableListOf<String>()
        val cleanStyle = deliveryStyle?.trim().orEmpty()
        if (cleanStyle.isNotEmpty()) parts.add(cleanStyle)
        if (speechRate != null && speechRate.isFinite()) {
            val clamped = speechRate.coerceIn(0.65, 1.6)
            val rateHint = when {
                clamped < 0.85 -> "slow, deliberate pace"
                clamped < 0.95 -> "slightly relaxed, slower pace"
                clamped > 1.25 -> "brisk, energetic fast pace"
                clamped > 1.05 -> "slightly upbeat, conversational pace"
                else -> ""
            }
            if (rateHint.isNotEmpty() && !cleanStyle.contains("pace", ignoreCase = true) && !cleanStyle.contains("tempo", ignoreCase = true)) {
                parts.add(rateHint)
            }
        }
        return parts.joinToString(", ")
    }

    suspend fun generateVoiceoverWav(
        runtime: HarnessRuntime,
        scriptText: String,
        voiceName: String = "Kore",
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        preferredTtsModel: String = "",
        deliveryStyle: String? = null,
        speechRate: Double? = null,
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
        val targetModel = ModelCatalog.normalizeModelIdInput(preferredTtsModel)
            .ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID }
        val effectiveStyle = buildEffectiveTtsStyle(deliveryStyle, speechRate)
        val chunks = RemotionAudioGenerator.splitScriptIntoTtsChunks(cleanScript, maxChars = 1600)
        if (chunks.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Teks skrip voiceover kosong."))
        }

        val chunkResults = ArrayList<Pair<ByteArray, String>>(chunks.size)
        val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(targetModel, "UTF-8")}:generateContent"
        for ((chunkIdx, chunkText) in chunks.withIndex()) {
            val textPart = JSONObject().put("text", chunkText)
            if (effectiveStyle.isNotBlank()) {
                textPart.put("speechMetadata", JSONObject().put("style", effectiveStyle))
            }
            val payload = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(textPart)),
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
            var chunkOut: Pair<ByteArray, String>? = null
            val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = targetModel)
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
                            lastErr = "[$targetModel] ${extractGeminiErrorMessage(raw, resp.code)}"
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
                }.onFailure { lastErr = "[$targetModel] ${it.message ?: lastErr}" }.getOrNull()
                if (out != null) {
                    chunkOut = out
                    break
                }
            }
            if (chunkOut == null) {
                val errDetail = if (chunks.size > 1) {
                    "$lastErr (bagian ${chunkIdx + 1}/${chunks.size})"
                } else {
                    lastErr
                }
                return@withContext Result.failure(IllegalStateException(errDetail))
            }
            chunkResults.add(chunkOut)
        }

        if (chunkResults.size == 1) {
            return@withContext Result.success(chunkResults.first())
        }
        val mergedWav = RemotionAudioGenerator.concatenateWavPcmTracks(
            tracks = chunkResults.map { it.first },
            pauseMs = 120,
        ) ?: return@withContext Result.failure(
            IllegalStateException(
                "[$targetModel] Model TTS mengembalikan format non-PCM yang tidak dapat digabung otomatis untuk naskah panjang (${chunkResults.size} bagian).",
            ),
        )
        Result.success(mergedWav to "audio/wav")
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
        val targetModel = ModelCatalog.normalizeModelIdInput(preferredImageModel)
            .ifBlank { ModelCatalog.DEFAULT_IMAGE_MODEL_ID }
        val imageModels = listOf(targetModel)
        val errors = mutableListOf<String>()
        var lastErr = "Model generator gambar tidak tersedia."
        for (m in imageModels) {
            val candidates = runtime.keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val isImagenModel = m.startsWith("imagen-", ignoreCase = true)
            val endpoint = if (isImagenModel) {
                "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:predict"
            } else {
                "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            }
            val isLegacy20Image = m.contains("2.0-flash", ignoreCase = true)
            val safeAspect = aspectRatio.ifBlank { "16:9" }
            val imagenAspect = when (safeAspect) {
                "1:1", "3:4", "4:3", "9:16", "16:9" -> safeAspect
                "3:2" -> "4:3"
                "2:3" -> "3:4"
                else -> "16:9"
            }
            for (cand in candidates) {
                val payload = if (isImagenModel) {
                    JSONObject()
                        .put("instances", JSONArray().put(JSONObject().put("prompt", prompt)))
                        .put(
                            "parameters",
                            JSONObject()
                                .put("sampleCount", 1)
                                .put("aspectRatio", imagenAspect),
                        )
                        .toString()
                } else {
                    val genCfg = JSONObject()
                    if (isLegacy20Image) {
                        genCfg.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                    } else {
                        genCfg
                            .put("responseModalities", JSONArray().put("IMAGE"))
                            .put("imageConfig", JSONObject().put("aspectRatio", safeAspect))
                    }
                    JSONObject()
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
                }
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toRequestBody(runtime.mediaJson))
                    .build()
                var cooldownToRecord: Pair<com.adamstudio.workspace.data.remote.GeminiKeyFailurePolicy, String>? = null
                val imgPair = suspendRunCatching {
                    runtime.quickClient.newCall(req).executeCancellable(runtime.activeCalls) { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            var found: Pair<String, String>? = null
                            if (isImagenModel) {
                                val pred = JSONObject(raw).optJSONArray("predictions")?.optJSONObject(0)
                                val data = pred?.optString("bytesBase64Encoded", "").orEmpty()
                                val mime = pred?.optString("mimeType", "image/png").orEmpty().ifBlank { "image/png" }
                                if (data.isNotBlank()) {
                                    found = mime to data
                                }
                            } else {
                                val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                                    ?.optJSONObject("content")?.optJSONArray("parts")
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
                            }
                            if (found == null) {
                                lastErr = "[$m] respons berhasil tetapi tidak berisi gambar"
                                errors.add(lastErr)
                            }
                            found
                        } else {
                            val errDetail = extractGeminiErrorMessage(raw, resp.code)
                            lastErr = "[$m] $errDetail"
                            errors.add(lastErr)
                            val retryAfterSec = resp.header("Retry-After")?.trim()?.toLongOrNull()
                            classifyGeminiKeyFailure(
                                statusCode = resp.code,
                                message = errDetail,
                                rawBody = raw,
                                retryAfterHeaderSec = retryAfterSec,
                            )?.let { policy ->
                                cooldownToRecord = policy to errDetail
                            }
                            null
                        }
                    }
                }.onFailure {
                    lastErr = "[$m] ${it.message ?: "kesalahan jaringan"}"
                    errors.add(lastErr)
                }.getOrNull()
                cooldownToRecord?.let { (policy, msg) ->
                    runtime.keyPoolManager.recordCooldown(
                        apiKey = cand.key,
                        durationMs = policy.durationMs,
                        reason = policy.reason,
                        statusCode = policy.statusCode,
                        model = m,
                        message = msg,
                        scope = policy.scope,
                    )
                }
                if (imgPair != null) return@withContext Result.success(imgPair)
            }
        }
        val combinedErr = errors.distinct().joinToString(" | ").ifBlank { lastErr }
        Result.failure(IllegalStateException(combinedErr))
    }
}
