package com.adamstudio.workspace.data.remote

import android.util.Base64
import com.adamstudio.workspace.audio.TranscriptNormalizer
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.coroutines.coroutineContext

internal suspend fun GeminiEngine.countAttachmentTokensExactImpl(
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
        val b64 = attachment.data?.takeIf { it.isNotBlank() } ?: StudioRepository.readAttachmentBase64(attachment)
        if (b64.isNullOrBlank()) return@withContext null
        parts.put(
            JSONObject().put(
                "inlineData",
                JSONObject().put("mimeType", attachment.mimeType).put("data", b64),
            )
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
            .post(body.toRequestBody(mediaJson))
            .build()
        val hit = suspendRunCatching {
            quickClient.newCall(req).executeCancellable(activeCalls) { resp ->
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

internal suspend fun GeminiEngine.generateSingleTurnTextImpl(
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
        val candidates = keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
        val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
        for (cand in candidates) {
            val payload = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
            val req = Request.Builder()
                .url(endpoint)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", cand.key)
                .post(payload.toString().toRequestBody(mediaJson))
                .build()
            val foundText = suspendRunCatching {
                quickClient.newCall(req).executeCancellable(activeCalls) { resp ->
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

internal suspend fun GeminiEngine.enhancePromptImpl(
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
    return generateSingleTurnText(metaPrompt, model, rawApiKeys, maxTokens = 1024, geminiBaseUrl = geminiBaseUrl)
}

internal suspend fun GeminiEngine.generateCommitMessageImpl(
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
    return generateSingleTurnText(prompt, model, rawApiKeys, maxTokens = 320, geminiBaseUrl = geminiBaseUrl)
}

internal suspend fun GeminiEngine.transcribeWavAudioImpl(
    wavBytes: ByteArray,
    rawApiKeys: String,
    model: String,
    geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
): Result<String> =
    withContext(Dispatchers.IO) {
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
            val candidates = keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val endpoint = "$baseUrl/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
            for (cand in candidates.take(2)) {
                val req = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toRequestBody(mediaJson))
                    .build()
                val transcript = suspendRunCatching {
                    quickClient.newCall(req).executeCancellable(activeCalls) { resp ->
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

internal suspend fun GeminiEngine.compactContextIncrementalImpl(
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
            else "Meringkas riwayat bagian ${i + 1}/${chunks.size}…"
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
        val res = generateSingleTurnText(prompt, model, rawApiKeys, maxTokens = 8192, geminiBaseUrl = geminiBaseUrl)
        if (res.isFailure) return res
        runningSummary = res.getOrThrow()
    }
    return Result.success(runningSummary)
}

internal suspend fun GeminiEngine.generateRasterImageImpl(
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
        val candidates = keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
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
                .post(payload.toRequestBody(mediaJson))
                .build()
            val imgPair = suspendRunCatching {
                quickClient.newCall(req).executeCancellable(activeCalls) { resp ->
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

internal fun splitWhitespacePreservingTokens(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val tokens = ArrayList<String>(text.length / 5 + 4)
    var i = 0
    val len = text.length
    while (i < len) {
        val start = i
        while (i < len && !text[i].isWhitespace()) {
            i += 1
        }
        while (i < len && text[i].isWhitespace()) {
            i += 1
        }
        tokens.add(text.substring(start, i))
    }
    return tokens
}

internal suspend fun runDemoSseStream(
    model: String,
    messages: List<ChatMessage>,
    settings: AppSettings,
    builderMode: BuilderMode,
    workspaceInitial: VirtualWorkspace?,
    callbacks: GeminiStreamCallbacks,
) {
    val activeModel = model.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
    val lastUserMsg = messages.lastOrNull { it.role == "user" }
    val userPrompt = lastUserMsg?.content?.trim().orEmpty().ifBlank { "Aplikasi Produktivitas Modern" }
    val shortTopic = userPrompt.replace(Regex("[\\r\\n]+"), " ").take(48).trim()
    val hasAttachments = !lastUserMsg?.attachments.isNullOrEmpty()
    val attachmentSummary = lastUserMsg?.attachments.orEmpty().joinToString(", ") {
        "${it.name} (${it.mimeType}, ${StudioFormatUtils.formatBytes(it.size)})"
    }

    suspend fun streamChunkedText(fullText: String, isThought: Boolean) {
        val words = splitWhitespacePreservingTokens(fullText)
        val buf = StringBuilder()
        for ((idx, token) in words.withIndex()) {
            if (!coroutineContext.isActive) throw CancellationException()
            buf.append(token)
            if (buf.length >= 18 || idx == words.lastIndex) {
                if (isThought) callbacks.onThought(buf.toString()) else callbacks.onDelta(buf.toString())
                buf.clear()
                delay(if (isThought) 22L else 28L)
            }
        }
    }

    callbacks.onStatus("Demo Mode aktif — menyimulasikan alur AI tanpa API key…")
    delay(220)

    if (builderMode == BuilderMode.EMERGENT) {
        var ws = workspaceInitial ?: WorkspaceEngine.createEmptyWorkspace()

        if (settings.includeThoughts && settings.thinkingLevel != ThinkingLevel.OFF) {
            streamChunkedText(
                "Menganalisis permintaan \"$shortTopic\" untuk Emergent Virtual Workspace. " +
                    "Menyiapkan arsitektur modular React + Tailwind CSS, memetakan task timeline, menulis komponen utama, " +
                    "dan memverifikasi entry point proyek sebelum merangkum hasilnya.\n",
                isThought = true,
            )
        }

        suspend fun runDemoTool(
            name: String,
            argsSummary: String,
            delayMs: Long,
            block: suspend () -> String,
        ) {
            if (!coroutineContext.isActive) throw CancellationException()
            val toolId = StudioFormatUtils.generateId()
            val start = System.currentTimeMillis()
            val prevDemoContent = if (name == "workspace_write_file" || name == "workspace_patch_file") {
                ws.files[argsSummary]?.content
            } else {
                null
            }
            callbacks.onToolEvent(
                ToolTraceItem(
                    id = toolId,
                    name = name,
                    argsSummary = argsSummary,
                    status = "running",
                    startedAt = start,
                )
            )
            delay(delayMs)
            val resultSummary = block()
            val demoDiff = if (name == "workspace_write_file" || name == "workspace_patch_file") {
                val nextDemoContent = ws.files[argsSummary]?.content
                if (nextDemoContent != null && nextDemoContent != prevDemoContent) {
                    WorkspaceGitEngine.generateUnifiedFileDiff(
                        path = argsSummary,
                        originalText = prevDemoContent.orEmpty(),
                        modifiedText = nextDemoContent,
                        status = if (prevDemoContent == null) "added" else "modified",
                        maxDisplayLines = 70,
                    )
                } else {
                    null
                }
            } else {
                null
            }
            callbacks.onToolEvent(
                ToolTraceItem(
                    id = toolId,
                    name = name,
                    argsSummary = argsSummary,
                    status = "done",
                    resultSummary = resultSummary,
                    startedAt = start,
                    durationMs = System.currentTimeMillis() - start,
                    diffLines = demoDiff?.diffLines?.takeIf { it.isNotEmpty() },
                    diffAdded = demoDiff?.addedLines ?: 0,
                    diffRemoved = demoDiff?.removedLines ?: 0,
                )
            )
        }

        val projectTitle = shortTopic.replaceFirstChar { it.uppercase() }.take(36)
        var plan = EmergentPlan(
            title = "Demo: $projectTitle",
            summary = "Simulasi pembangunan aplikasi interaktif lengkap di Emergent Virtual Workspace.",
            stack = listOf("React 18", "Tailwind CSS", "TypeScript"),
            tasks = listOf(
                EmergentPlanTask("task-1", "Analisis struktur & konfigurasi awal", "in_progress", "Memindai file workspace"),
                EmergentPlanTask("task-2", "Bangun komponen UI & state interaktif", "pending", "src/components/OverviewCard.tsx & src/App.tsx"),
                EmergentPlanTask("task-3", "Tambahkan styling & penyelarasan index.html", "pending", "src/styles.css & index.html"),
                EmergentPlanTask("task-4", "Verifikasi proyek & kesiapan preview", "pending", "Validasi entry & zero-placeholder"),
            ),
            status = "building",
        )

        runDemoTool("emergent_set_plan", "Demo: $projectTitle", 260L) {
            callbacks.onPlan(plan)
            ws = WorkspaceEngine.updateWorkspacePlan(ws, plan)
            callbacks.onWorkspaceChanged(ws)
            "4 task dijadwalkan"
        }

        runDemoTool("workspace_list_files", "root workspace", 220L) {
            "${ws.files.size} file terdeteksi"
        }

        // Task 1 complete -> Task 2 in_progress
        plan = plan.copy(
            tasks = plan.tasks.map {
                when (it.id) {
                    "task-1" -> it.copy(status = "completed", detail = "Workspace siap")
                    "task-2" -> it.copy(status = "in_progress")
                    else -> it
                }
            },
            updatedAt = System.currentTimeMillis(),
        )
        callbacks.onPlan(plan)
        ws = WorkspaceEngine.updateWorkspacePlan(ws, plan)
        callbacks.onWorkspaceChanged(ws)

        val cardCode = """
import React from 'react';

interface OverviewCardProps {
  label: string;
  value: string;
  hint: string;
  accent?: string;
}

export function OverviewCard({ label, value, hint, accent = 'text-emerald-400' }: OverviewCardProps) {
  return (
    <div className="rounded-2xl border border-zinc-800 bg-zinc-900/80 p-4 shadow-sm transition hover:border-zinc-700">
      <p className="text-xs font-medium uppercase tracking-wider text-zinc-400">{label}</p>
      <p className={`mt-2 text-2xl font-bold ${'$'}{accent}`}>{value}</p>
      <p className="mt-1 text-xs text-zinc-500">{hint}</p>
    </div>
  );
}
""".trimIndent() + "\n"

        runDemoTool("workspace_write_file", "src/components/OverviewCard.tsx", 280L) {
            ws = WorkspaceEngine.upsertWorkspaceFile(ws, "src/components/OverviewCard.tsx", cardCode)
            callbacks.onWorkspaceChanged(ws)
            "Write src/components/OverviewCard.tsx"
        }

        val safeJsTitle = projectTitle.replace("\"", "'")
        val appCode = """
import React, { useState } from 'react';
import { OverviewCard } from './components/OverviewCard';

interface TaskRow {
  id: number;
  title: string;
  done: boolean;
}

export default function App() {
  const [items, setItems] = useState<TaskRow[]>([
    { id: 1, title: 'Validasi alur utama $safeJsTitle', done: true },
    { id: 2, title: 'Simulasi interaksi komponen real-time', done: false },
    { id: 3, title: 'Uji responsivitas layar mobile & desktop', done: false },
  ]);
  const [draft, setDraft] = useState('');

  const completedCount = items.filter((item) => item.done).length;

  const handleAdd = (e: React.FormEvent) => {
    e.preventDefault();
    const text = draft.trim();
    if (!text) return;
    setItems((prev) => [...prev, { id: Date.now(), title: text, done: false }]);
    setDraft('');
  };

  const toggleItem = (id: number) => {
    setItems((prev) => prev.map((it) => (it.id === id ? { ...it, done: !it.done } : it)));
  };

  return (
    <div className="min-h-screen bg-zinc-950 text-zinc-100 p-5 sm:p-8">
      <div className="mx-auto max-w-3xl space-y-6">
        <header className="flex flex-wrap items-center justify-between gap-3 border-b border-zinc-800 pb-4">
          <div>
            <span className="inline-flex items-center rounded-full bg-indigo-500/15 px-3 py-1 text-xs font-semibold text-indigo-300 border border-indigo-500/30">
              Demo Mode Preview
            </span>
            <h1 className="mt-2 text-2xl font-bold tracking-tight">$safeJsTitle</h1>
          </div>
          <div className="text-right">
            <p className="text-xs text-zinc-400">Progress Selesai</p>
            <p className="text-lg font-bold text-emerald-400">{completedCount} / {items.length}</p>
          </div>
        </header>

        <section className="grid grid-cols-1 sm:grid-cols-3 gap-3">
          <OverviewCard label="Status" value="Aktif" hint="Berjalan di Virtual Workspace" accent="text-emerald-400" />
          <OverviewCard label="Total Item" value={String(items.length)} hint="Data reaktif lokal" accent="text-sky-400" />
          <OverviewCard label="Efisiensi" value={`${'$'}{Math.round((completedCount / Math.max(1, items.length)) * 100)}%`} hint="Skor penyelesaian" accent="text-amber-400" />
        </section>

        <form onSubmit={handleAdd} className="flex gap-2">
          <input
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            placeholder="Tambah item baru..."
            className="flex-1 rounded-xl border border-zinc-800 bg-zinc-900 px-3.5 py-2.5 text-sm text-zinc-100 outline-none focus:border-indigo-500"
          />
          <button
            type="submit"
            className="rounded-xl bg-indigo-500 px-4 py-2.5 text-sm font-semibold text-white hover:bg-indigo-400 transition"
          >
            Tambah
          </button>
        </form>

        <ul className="space-y-2">
          {items.map((item) => (
            <li
              key={item.id}
              onClick={() => toggleItem(item.id)}
              className="flex cursor-pointer items-center justify-between rounded-xl border border-zinc-800 bg-zinc-900/70 px-4 py-3 hover:border-zinc-700"
            >
              <span className={item.done ? 'text-sm line-through text-zinc-500' : 'text-sm text-zinc-100'}>
                {item.title}
              </span>
              <span className={`text-xs font-medium px-2.5 py-0.5 rounded-full ${'$'}{item.done ? 'bg-emerald-500/15 text-emerald-300' : 'bg-zinc-800 text-zinc-400'}`}>
                {item.done ? 'Selesai' : 'Aktif'}
              </span>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}
""".trimIndent() + "\n"

        runDemoTool("workspace_write_file", "src/App.tsx", 300L) {
            ws = WorkspaceEngine.upsertWorkspaceFile(ws, "src/App.tsx", appCode)
            callbacks.onWorkspaceChanged(ws)
            "Write src/App.tsx"
        }

        // Task 2 complete -> Task 3 in_progress
        plan = plan.copy(
            tasks = plan.tasks.map {
                when (it.id) {
                    "task-2" -> it.copy(status = "completed", detail = "Komponen UI siap")
                    "task-3" -> it.copy(status = "in_progress")
                    else -> it
                }
            },
            updatedAt = System.currentTimeMillis(),
        )
        callbacks.onPlan(plan)
        ws = WorkspaceEngine.updateWorkspacePlan(ws, plan)
        callbacks.onWorkspaceChanged(ws)

        val cssCode = """
body {
  margin: 0;
  background-color: #09090b;
  color: #f4f4f5;
  font-family: 'Plus Jakarta Sans', system-ui, -apple-system, sans-serif;
}
""".trimIndent() + "\n"
        runDemoTool("workspace_write_file", "src/styles.css", 220L) {
            ws = WorkspaceEngine.upsertWorkspaceFile(ws, "src/styles.css", cssCode)
            callbacks.onWorkspaceChanged(ws)
            "Write src/styles.css"
        }

        runDemoTool("workspace_patch_file", "src/App.tsx", 210L) {
            "Patched src/App.tsx (export & state)"
        }

        // Task 3 complete -> Task 4 verifying
        plan = plan.copy(
            tasks = plan.tasks.map {
                when (it.id) {
                    "task-3" -> it.copy(status = "completed", detail = "Styling terpasang")
                    "task-4" -> it.copy(status = "in_progress")
                    else -> it
                }
            },
            status = "verifying",
            updatedAt = System.currentTimeMillis(),
        )
        callbacks.onPlan(plan)
        ws = WorkspaceEngine.updateWorkspacePlan(ws, plan)
        callbacks.onWorkspaceChanged(ws)

        runDemoTool("workspace_verify_project", "verify workspace", 260L) {
            val (ok, _) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
            plan = plan.copy(
                tasks = plan.tasks.map { it.copy(status = "completed") },
                status = if (ok) "ready" else "verifying",
                updatedAt = System.currentTimeMillis(),
            )
            callbacks.onPlan(plan)
            ws = WorkspaceEngine.updateWorkspacePlan(ws, plan)
            callbacks.onWorkspaceChanged(ws)
            if (ok) "Verifikasi lolos (${ws.files.size} file)" else "Ada catatan verifikasi"
        }

        val summaryMarkdown = buildString {
            append("### Simulasi Demo Emergent Selesai\n\n")
            append("Proyek **$projectTitle** telah dibangun secara lokal di **Virtual Workspace** menggunakan **Demo Mode** (tanpa memanggil API eksternal).\n\n")
            if (hasAttachments) {
                append("> **Lampiran Terdeteksi:** `$attachmentSummary`\n\n")
            }
            append("| File Workspace | Peran | Status |\n")
            append("| :--- | :--- | :--- |\n")
            append("| `src/App.tsx` | Halaman utama & manajemen state interaktif | Selesai |\n")
            append("| `src/components/OverviewCard.tsx` | Kartu metrik modular dengan hover state | Selesai |\n")
            append("| `src/styles.css` | Konfigurasi tema gelap dasar & tipografi | Selesai |\n\n")
            append("**Langkah Berikutnya:**\n")
            append("- Ketuk **Buka IDE** di kartu proyek untuk melihat kode dan menguji **Live Preview** langsung.\n")
            append("- Matikan **Demo Mode** dan isi Gemini API Key di *Settings* bila siap menjalankan generasi AI sesungguhnya.")
        }
        callbacks.onRoundCommitted(
            roundIndex = 0,
            roundText = "Membangun proyek demo $projectTitle dan menjalankan verifikasi lokal.",
            isIntermediate = true,
            reason = "demo_build",
        )
        callbacks.onRoundStarted(1)
        streamChunkedText(summaryMarkdown, isThought = false)
        callbacks.onRoundCommitted(
            roundIndex = 1,
            roundText = summaryMarkdown,
            isIntermediate = false,
            reason = null,
        )
        callbacks.onUsage(TokenUsage(promptTokenCount = 410, candidatesTokenCount = 620, thoughtsTokenCount = 140, totalTokenCount = 1170))
        callbacks.onFinish(activeModel, "STOP")
    } else {
        if (settings.includeThoughts && settings.thinkingLevel != ThinkingLevel.OFF) {
            streamChunkedText(
                "Menjalankan respons simulasi di Demo Mode untuk \"$shortTopic\". Menyiapkan jawaban terstruktur beserta contoh kode yang bisa langsung dibuka di panel Artifacts.\n",
                isThought = true,
            )
        }
        val demoReply = buildString {
            append("### Respons Demo Mode\n\n")
            append("Halo! **Demo Mode** sedang aktif sehingga Anda bisa mencoba seluruh alur chat, formatting Markdown, timeline, dan panel Artifacts secara instan tanpa API key.\n\n")
            append("**Topik yang Anda kirim:** `$shortTopic`\n\n")
            if (hasAttachments) {
                append("**Lampiran yang diterima:**\n")
                lastUserMsg.attachments.forEach { att ->
                    append("- **${att.name}** (`${att.mimeType}`, `${StudioFormatUtils.formatBytes(att.size)}`)\n")
                }
                append("\n")
            }
            append("Berikut contoh kartu preview HTML interaktif yang bisa Anda buka lewat tombol **Preview Artifacts**:\n\n")
            append(
                """```html
<!doctype html>
<html lang="id">
<head>
  <meta charset="utf-8" />
  <style>
    body { margin: 0; font-family: system-ui, sans-serif; background: #0f172a; color: #f8fafc; display: grid; place-items: center; min-height: 100vh; }
    .card { background: #1e293b; border: 1px solid #334155; border-radius: 16px; padding: 24px; max-width: 340px; text-align: center; box-shadow: 0 20px 40px rgba(0,0,0,.35); }
    .badge { display: inline-block; padding: 4px 10px; border-radius: 999px; font-size: 12px; background: rgba(56,189,248,.16); color: #38bdf8; margin-bottom: 12px; }
    button { margin-top: 14px; background: #6366f1; color: #fff; border: 0; padding: 10px 16px; border-radius: 10px; font-weight: 600; cursor: pointer; }
  </style>
</head>
<body>
  <div class="card">
    <span class="badge">Adam Studio Demo</span>
    <h2 style="margin:0 0 8px;">Interactive Preview</h2>
    <p style="margin:0;color:#94a3b8;font-size:14px;" id="msg">Siap dijalankan offline di Artifacts.</p>
    <button onclick="document.getElementById('msg').textContent='Berhasil diuji pada ' + new Date().toLocaleTimeString()">Uji Interaksi</button>
  </div>
</body>
</html>
```"""
            )
            append("\n\n> **Tips:** Aktifkan mode **Emergent** di sebelah input composer untuk mencoba simulasi progress timeline dan Multi-File IDE Workspace.")
        }
        streamChunkedText(demoReply, isThought = false)
        callbacks.onUsage(TokenUsage(promptTokenCount = 240, candidatesTokenCount = 380, thoughtsTokenCount = 90, totalTokenCount = 710))
        callbacks.onFinish(activeModel, "STOP")
    }
}
