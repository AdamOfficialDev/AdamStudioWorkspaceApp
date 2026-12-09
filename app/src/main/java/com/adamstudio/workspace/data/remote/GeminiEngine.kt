package com.adamstudio.workspace.data.remote

import android.util.Base64
import com.adamstudio.workspace.audio.TranscriptNormalizer
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.DeviceSafetyMode
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentClarificationOption
import com.adamstudio.workspace.data.model.EmergentClarificationQuestion
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.GroundingSource
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.UrlContextItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

interface GeminiStreamCallbacks {
    fun onDelta(text: String)
    fun onThought(text: String)
    fun onStatus(message: String)
    fun onToolEvent(event: ToolTraceItem)
    fun onClarification(clarification: EmergentClarification)
    fun onPlan(plan: EmergentPlan)
    fun onWorkspaceChanged(workspace: VirtualWorkspace)
    fun onGrounding(grounding: GroundingMetadataInfo)
    fun onUsage(usage: TokenUsage)
    fun onFinish(usedModel: String, finishReason: String?)
    fun onError(message: String, retryable: Boolean)
}

class GeminiEngine(
    private val keyPoolManager: KeyPoolCooldownManager,
    private val gitHubClient: GitHubClient,
    private val daytonaClient: DaytonaClient,
) {
    private val streamClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val quickClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    private val universalMasterSkill = listOf(
        "[ADAM STUDIO UNIVERSAL PRINCIPAL SKILL — AKTIF UNTUK SEMUA MODEL]",
        "1. Zero-Placeholder Rule: Dilarang menyingkat kode dengan \"// TODO\", \"// ...\", atau implementasi setengah jadi. Semua kode dan solusi wajib utuh dan siap jalan.",
        "2. Engineering Rigor: Pastikan konsistensi nama variabel, tipe data, path import, null/error handling, dan edge-case sebelum menyusun jawaban akhir.",
        "3. UI/UX Craftsmanship: Setiap antarmuka wajib memiliki hierarki tipografi yang jelas, kontras tinggi, aksesibilitas, serta responsif penuh dari mobile (360px) hingga desktop lebar.",
        "4. Clarity & Honesty: Sampaikan fakta teknis yang terverifikasi, tanpa mengarang API atau perilaku yang tidak ada.",
    ).joinToString("\n")

    private val emergentAgentSkill = listOf(
        "[EMERGENT E1 AUTONOMOUS APP BUILDER WORKFLOW — ALA EMERGENT.SH]",
        "Kamu adalah Product Architect & Autonomous App Builder di Multi-File Virtual Workspace yang terhubung ke Code Editor & Live Preview.",
        "IKUTI SIKLUS EMERGENT SECARA CERDAS:",
        "0. DISCOVERY & SUGGESTIONS (WAJIB UNTUK IDE BARU / PERMINTAAN TERBUKA):",
        "   - Jika user baru memulai ide aplikasi/fitur besar dan belum merinci fitur, gaya visual, atau alur pengguna, PANGGIL tool `emergent_ask_clarification` TERLEBIH DAHULU sebelum menulis kode!",
        "   - Buat 2-4 pertanyaan terstruktur: (a) Fitur Inti (`multiple` + `allowCustomInput: true`), (b) Gaya Visual / UX (`single`), (c) Target Pengguna / Integrasi.",
        "   - Setelah memanggil `emergent_ask_clarification`, HENTIKAN pemanggilan tool build di giliran ini.",
        "   - LEWATI Langkah 0 jika user baru saja menjawab klarifikasi, memberi spesifikasi file-level detail, meminta perbaikan bug/error, atau berkata \"langsung buat / pakai rekomendasi AI\".",
        "1. PLANNING: Di awal pembangunan/perubahan kode, WAJIB panggil `emergent_set_plan`.",
        "2. INSPECT: Gunakan `workspace_list_files`, `workspace_search`, `workspace_file_outline`, dan `workspace_read_file` secara terarah.",
        "3. BUILD MODULAR: Buat & edit file lewat `workspace_write_file` atau `workspace_patch_file`. Untuk app React baru gunakan entry src/App.tsx.",
        "4. PROGRESS TRACKING: Update progres setiap task via `emergent_update_task`.",
        "5. SELF-VERIFICATION: Panggil `workspace_verify_project` sebelum menulis ringkasan akhir.",
        "6. FINAL REPORT: Jangan tulis ulang semua kode ke chat; berikan ringkasan elegan fitur, file, hasil verifikasi, dan saran lanjutan.",
    ).joinToString("\n")

    suspend fun runChatStream(
        model: String,
        messages: List<ChatMessage>,
        settings: AppSettings,
        builderMode: BuilderMode,
        workspaceInitial: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        sessionSystemInstruction: String?,
        continueFrom: String?,
        callbacks: GeminiStreamCallbacks,
    ) = withContext(Dispatchers.IO) {
        if (settings.demoMode) {
            runDemoSseStream(
                model = model,
                messages = messages,
                settings = settings,
                builderMode = builderMode,
                workspaceInitial = workspaceInitial,
                callbacks = callbacks,
            )
            return@withContext
        }

        // Optional Server URL proxy mode
        val serverUrl = settings.serverUrl.trim().trimEnd('/')
        if (serverUrl.isNotBlank()) {
            val handled = tryServerUrlChat(
                serverUrl = serverUrl,
                model = model,
                messages = messages,
                settings = settings,
                builderMode = builderMode,
                workspaceInitial = workspaceInitial,
                githubProject = githubProject,
                sessionSystemInstruction = sessionSystemInstruction,
                continueFrom = continueFrom,
                callbacks = callbacks,
            )
            if (handled) return@withContext
        }

        val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
        if (apiKeys.isEmpty()) {
            callbacks.onError("Gemini API Key belum diisi. Tambahkan di Settings atau aktifkan Demo Mode.", false)
            return@withContext
        }

        val isEmergent = builderMode == BuilderMode.EMERGENT
        var currentWorkspace = workspaceInitial ?: if (isEmergent) WorkspaceEngine.createEmptyWorkspace() else null
        val daytonaActive = !settings.daytonaApiKey.isBlank()
        val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled
        val activeDeclarations = JSONArray().apply {
            if (hasGitHubTools) buildGitHubDeclarations().forEach { put(it) }
            if (isEmergent) buildWorkspaceDeclarations().forEach { put(it) }
            if (isEmergent && daytonaActive) buildDaytonaDeclarations().forEach { put(it) }
        }

        val daytonaHint = if (isEmergent && daytonaActive) {
            "[DAYTONA CLOUD SANDBOX AKTIF]\nTool sandbox_run_command, sandbox_start_preview, dan sandbox_clone_github tersedia."
        } else {
            ""
        }

        val sysPrompt = listOfNotNull(
            universalMasterSkill,
            if (isEmergent) emergentAgentSkill else null,
            daytonaHint.ifBlank { null },
            sessionSystemInstruction?.takeIf { it.isNotBlank() } ?: settings.systemInstruction.takeIf { it.isNotBlank() },
            gitHubClient.buildProjectSystemSection(githubProject).ifBlank { null },
        ).joinToString("\n\n")

        val workingContents = buildGeminiContents(messages, continueFrom)
        val declarationsEnabled = activeDeclarations.length() > 0

        val readOnlyTools = setOf(
            "workspace_list_files", "workspace_search", "workspace_read_file",
            "workspace_read_files", "workspace_file_outline",
            "github_list_files", "github_search_code", "github_read_file",
        )
        val mutatingTools = setOf(
            "workspace_write_file", "workspace_patch_file", "workspace_delete_file",
            "sandbox_clone_github", "sandbox_run_command",
        )
        val readCache = HashMap<String, JSONObject>()
        var clarificationEmitted = false
        var wroteFilesInRun = false
        var activeModel = model.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isEmergent) 28 else 8
        var finalFinishReason: String? = null
        val latestUserPrompt = messages.lastOrNull { it.role == "user" }?.content.orEmpty()

        for (round in 0 until maxRounds) {
            if (!coroutineContext.isActive) throw CancellationException()
            val roundTools = if (clarificationEmitted || !declarationsEnabled) null else activeDeclarations

            val result = streamSingleRound(
                targetModel = activeModel,
                apiKeys = apiKeys,
                contents = workingContents,
                systemInstruction = sysPrompt,
                maxOutputTokens = settings.maxOutputTokens,
                includeThoughts = settings.includeThoughts,
                thinkingLevel = settings.thinkingLevel,
                functionDeclarations = roundTools,
                enableGoogleSearch = settings.enableGoogleSearch && roundTools == null,
                enableUrlContext = settings.enableUrlContext && roundTools == null,
                autoFallback = settings.autoFallbackOnOverload,
                fallbackModel = settings.fallbackModel,
                callbacks = callbacks,
            )

            if (!result.ok) {
                callbacks.onError(result.errorMessage ?: "Stream Gemini gagal.", result.retryable)
                return@withContext
            }

            activeModel = result.usedModel
            finalFinishReason = result.finishReason

            if (result.functionCalls.isEmpty()) {
                break
            }

            // Append model turn containing functionCall parts
            workingContents.put(
                JSONObject()
                    .put("role", "model")
                    .put("parts", result.modelPartsJson)
            )

            val responseParts = JSONArray()
            for (fc in result.functionCalls) {
                val toolId = StudioFormatUtils.generateId()
                val argsSummary = summarizeToolArgs(fc.name, fc.args)
                var trace = ToolTraceItem(
                    id = toolId,
                    name = fc.name,
                    argsSummary = argsSummary,
                    status = "running",
                    startedAt = System.currentTimeMillis(),
                )
                callbacks.onToolEvent(trace)

                val cacheKey = "${fc.name}::$argsSummary"
                val startedAt = System.currentTimeMillis()
                val execOutput: Pair<Boolean, JSONObject> = if (readOnlyTools.contains(fc.name) && readCache.containsKey(cacheKey)) {
                    true to readCache[cacheKey]!!
                } else {
                    executeAgentTool(
                        name = fc.name,
                        args = fc.args,
                        workspace = currentWorkspace,
                        githubProject = githubProject,
                        settings = settings,
                        latestUserPrompt = latestUserPrompt,
                        onWorkspaceUpdate = { nextWs ->
                            currentWorkspace = nextWs
                            callbacks.onWorkspaceChanged(nextWs)
                        },
                        onClarification = { clar ->
                            clarificationEmitted = true
                            callbacks.onClarification(clar)
                        },
                        onPlan = { plan ->
                            callbacks.onPlan(plan)
                        },
                        onStatus = { msg -> callbacks.onStatus(msg) },
                    )
                }

                if (execOutput.first && (fc.name == "workspace_write_file" || fc.name == "workspace_patch_file")) {
                    wroteFilesInRun = true
                }
                if (readOnlyTools.contains(fc.name) && execOutput.first) {
                    readCache[cacheKey] = execOutput.second
                }
                if (mutatingTools.contains(fc.name)) {
                    readCache.clear()
                }

                val duration = System.currentTimeMillis() - startedAt
                val summaryText = execOutput.second.optString("summary")
                    .ifBlank { if (execOutput.first) "Selesai" else execOutput.second.optString("error", "Gagal") }
                trace = trace.copy(
                    status = if (execOutput.first) "done" else "error",
                    resultSummary = summaryText.take(140),
                    durationMs = duration,
                )
                callbacks.onToolEvent(trace)

                responseParts.put(
                    JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", fc.name)
                            .put("response", JSONObject().put("result", execOutput.second)),
                    )
                )
            }

            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", responseParts)
            )

            if (clarificationEmitted) {
                // One more round with tools disabled to let model emit a concise intro
                continue
            }
        }

        val currentWsSnapshot = currentWorkspace
        val currentPlanSnapshot = currentWsSnapshot?.plan
        if (!clarificationEmitted && currentPlanSnapshot != null && currentPlanSnapshot.tasks.isNotEmpty()) {
            val allCompleted = currentPlanSnapshot.tasks.all { it.status == "completed" }
            val reconciledTasks = if (!allCompleted && wroteFilesInRun && finalFinishReason == "STOP") {
                currentPlanSnapshot.tasks.map { t ->
                    if (t.status == "in_progress") t.copy(status = "completed") else t
                }
            } else {
                currentPlanSnapshot.tasks
            }
            val nowDone = reconciledTasks.all { it.status == "completed" }
            val targetPlanStatus = when {
                nowDone -> "ready"
                reconciledTasks.any { it.status == "failed" } && reconciledTasks.none { it.status == "in_progress" } -> "error"
                else -> currentPlanSnapshot.status
            }
            if (reconciledTasks != currentPlanSnapshot.tasks || targetPlanStatus != currentPlanSnapshot.status) {
                val reconciledPlan = currentPlanSnapshot.copy(
                    tasks = reconciledTasks,
                    status = targetPlanStatus,
                    updatedAt = System.currentTimeMillis(),
                )
                val updatedWs = WorkspaceEngine.updateWorkspacePlan(currentWsSnapshot, reconciledPlan)
                currentWorkspace = updatedWs
                callbacks.onPlan(reconciledPlan)
                callbacks.onWorkspaceChanged(updatedWs)
            }
        }

        callbacks.onFinish(activeModel, finalFinishReason)
    }

    private data class FunctionCallItem(val name: String, val args: JSONObject)

    private data class SingleRoundResult(
        val ok: Boolean,
        val usedModel: String,
        val finishReason: String? = null,
        val functionCalls: List<FunctionCallItem> = emptyList(),
        val modelPartsJson: JSONArray = JSONArray(),
        val errorMessage: String? = null,
        val retryable: Boolean = false,
    )

    private suspend fun streamSingleRound(
        targetModel: String,
        apiKeys: List<String>,
        contents: JSONArray,
        systemInstruction: String,
        maxOutputTokens: Int,
        includeThoughts: Boolean,
        thinkingLevel: ThinkingLevel,
        functionDeclarations: JSONArray?,
        enableGoogleSearch: Boolean,
        enableUrlContext: Boolean,
        autoFallback: Boolean,
        fallbackModel: String,
        callbacks: GeminiStreamCallbacks,
    ): SingleRoundResult {
        val modelsToTry = buildList {
            add(targetModel)
            if (autoFallback && fallbackModel.isNotBlank() && fallbackModel != targetModel) {
                add(fallbackModel)
            }
        }

        var lastError = "Semua API key sibuk atau gagal terhubung."
        var lastRetryable = true

        for ((mIdx, currentModel) in modelsToTry.withIndex()) {
            if (mIdx > 0) {
                callbacks.onStatus("Model utama penuh. Beralih otomatis ke $currentModel…")
            }

            val candidates = keyPoolManager.buildOrderedCandidates(apiKeys, targetModel = currentModel)
            val usable = candidates.take(maxOf(candidates.size, 1))
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/${
                URLEncoder.encode(currentModel, "UTF-8")
            }:streamGenerateContent?alt=sse"

            var currentThinking = ModelCatalog.resolveValidThinkingLevel(currentModel, thinkingLevel)
            var wantsThinking = currentThinking != ThinkingLevel.OFF ||
                Regex("gemini-2\\.5|gemini-3|gemini-4", RegexOption.IGNORE_CASE).containsMatchIn(currentModel)
            var useTools = functionDeclarations != null && functionDeclarations.length() > 0
            var useSearch = enableGoogleSearch
            var useUrl = enableUrlContext
            var useToolConfig = true

            var keyIndex = 0
            var attempt = 0
            val maxAttempts = (usable.size * 2).coerceIn(2, 10)

            while (attempt < maxAttempts) {
                if (!coroutineContext.isActive) throw CancellationException()
                attempt += 1
                val cand = usable[keyIndex % usable.size]

                val payload = buildGeminiPayload(
                    contents = contents,
                    systemInstruction = systemInstruction,
                    maxOutputTokens = maxOutputTokens,
                    includeThoughts = includeThoughts && currentThinking != ThinkingLevel.OFF,
                    thinkingLevel = currentThinking,
                    withThinkingConfig = wantsThinking,
                    functionDeclarations = if (useTools) functionDeclarations else null,
                    withGoogleSearch = useSearch,
                    withUrlContext = useUrl,
                    withToolConfig = useToolConfig,
                )

                val request = Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cand.key)
                    .post(payload.toString().toRequestBody(mediaJson))
                    .build()

                try {
                    val call = streamClient.newCall(request)
                    call.execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body ?: error("Response stream kosong")
                            val reader = BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8))
                            val functionCalls = mutableListOf<FunctionCallItem>()
                            val modelParts = JSONArray()
                            var finishReason: String? = null
                            val dataBuf = StringBuilder()

                            fun flushBlock() {
                                val rawJson = dataBuf.toString().trim()
                                dataBuf.clear()
                                if (rawJson.isEmpty() || rawJson == "[DONE]") return
                                val chunk = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
                                chunk.optJSONObject("error")?.let { errObj ->
                                    error(errObj.optString("message", "Gemini stream error"))
                                }
                                chunk.optJSONObject("usageMetadata")?.let { u ->
                                    callbacks.onUsage(
                                        TokenUsage(
                                            promptTokenCount = u.optInt("promptTokenCount").takeIf { u.has("promptTokenCount") },
                                            candidatesTokenCount = u.optInt("candidatesTokenCount").takeIf { u.has("candidatesTokenCount") },
                                            thoughtsTokenCount = u.optInt("thoughtsTokenCount").takeIf { u.has("thoughtsTokenCount") },
                                            totalTokenCount = u.optInt("totalTokenCount").takeIf { u.has("totalTokenCount") },
                                        )
                                    )
                                }
                                val candidate = chunk.optJSONArray("candidates")?.optJSONObject(0) ?: return
                                candidate.optString("finishReason").takeIf { it.isNotBlank() }?.let {
                                    finishReason = it
                                }
                                val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                                if (parts != null) {
                                    for (i in 0 until parts.length()) {
                                        val part = parts.optJSONObject(i) ?: continue
                                        val isThought = part.optBoolean("thought", false)
                                        val text = if (part.has("text")) part.optString("text") else ""
                                        val fc = part.optJSONObject("functionCall")
                                        when {
                                            isThought && text.isNotEmpty() -> callbacks.onThought(text)
                                            fc != null -> {
                                                modelParts.put(part)
                                                functionCalls.add(
                                                    FunctionCallItem(
                                                        name = fc.optString("name"),
                                                        args = fc.optJSONObject("args") ?: JSONObject(),
                                                    )
                                                )
                                            }
                                            text.isNotEmpty() -> {
                                                modelParts.put(part)
                                                callbacks.onDelta(text)
                                            }
                                        }
                                    }
                                }
                                extractGrounding(candidate)?.let { callbacks.onGrounding(it) }
                            }

                            while (coroutineContext.isActive) {
                                val line = reader.readLine() ?: break
                                if (line.isBlank()) {
                                    if (dataBuf.isNotEmpty()) flushBlock()
                                } else if (line.startsWith("data:")) {
                                    dataBuf.append(line.removePrefix("data:").trimStart()).append('\n')
                                }
                            }
                            if (dataBuf.isNotEmpty()) flushBlock()

                            return SingleRoundResult(
                                ok = true,
                                usedModel = currentModel,
                                finishReason = finishReason,
                                functionCalls = functionCalls,
                                modelPartsJson = modelParts,
                            )
                        }

                        val errText = resp.body?.string().orEmpty()
                        val parsedMsg = extractGeminiErrorMessage(errText, resp.code)
                        lastError = parsedMsg

                        if (resp.code == 400) {
                            if (wantsThinking && errText.contains("thinking", ignoreCase = true)) {
                                when (currentThinking) {
                                    ThinkingLevel.OFF -> currentThinking = ThinkingLevel.MINIMAL
                                    ThinkingLevel.MINIMAL -> currentThinking = ThinkingLevel.LOW
                                    else -> wantsThinking = false
                                }
                                continue
                            }
                            if ((useSearch || useUrl) && Regex("url_?context|google_?search|tool|combination", RegexOption.IGNORE_CASE).containsMatchIn(errText)) {
                                if (useTools) {
                                    useSearch = false
                                    useUrl = false
                                } else if (useUrl) {
                                    useUrl = false
                                } else {
                                    useSearch = false
                                }
                                continue
                            }
                            if (useTools && useToolConfig && Regex("toolConfig|functionCallingConfig", RegexOption.IGNORE_CASE).containsMatchIn(errText)) {
                                useToolConfig = false
                                continue
                            }
                            if (useTools && Regex("tool|function", RegexOption.IGNORE_CASE).containsMatchIn(errText)) {
                                useTools = false
                                continue
                            }
                        }

                        val isBadKey = resp.code == 401 || resp.code == 403 ||
                            (resp.code == 400 && Regex("api.?key|expired|invalid|quota", RegexOption.IGNORE_CASE).containsMatchIn(parsedMsg))
                        if (isBadKey || resp.code == 429 || resp.code in 500..599) {
                            val coolMs = when {
                                isBadKey -> 900_000L
                                resp.code == 429 -> 60_000L
                                else -> 15_000L
                            }
                            keyPoolManager.recordCooldown(
                                apiKey = cand.key,
                                durationMs = coolMs,
                                reason = if (isBadKey) "invalid_key" else if (resp.code == 429) "rate_limit" else "overload",
                                statusCode = resp.code,
                                model = currentModel,
                                message = parsedMsg,
                                scope = if (resp.code == 429) "model" else "global",
                            )
                            keyIndex += 1
                            if (usable.size > 1) {
                                callbacks.onStatus("${cand.label} (${resp.code}). Merotasi ke ${usable[keyIndex % usable.size].label}…")
                                delay(220)
                                continue
                            } else if (resp.code >= 500 || resp.code == 429) {
                                callbacks.onStatus("Server $currentModel sibuk (${resp.code}). Mencoba ulang…")
                                delay(1200)
                                continue
                            }
                        }
                        lastRetryable = resp.code == 429 || resp.code >= 500
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e.message ?: "Koneksi terputus"
                    lastRetryable = true
                    keyPoolManager.recordCooldown(cand.key, 15_000L, "network", 502, currentModel, lastError, "global")
                    keyIndex += 1
                    delay(450)
                }
            }
        }

        return SingleRoundResult(
            ok = false,
            usedModel = targetModel,
            errorMessage = lastError,
            retryable = lastRetryable,
        )
    }

    private suspend fun tryServerUrlChat(
        serverUrl: String,
        model: String,
        messages: List<ChatMessage>,
        settings: AppSettings,
        builderMode: BuilderMode,
        workspaceInitial: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        sessionSystemInstruction: String?,
        continueFrom: String?,
        callbacks: GeminiStreamCallbacks,
    ): Boolean {
        return try {
            val msgsArr = JSONArray()
            messages.forEach { m ->
                val obj = JSONObject()
                    .put("id", m.id)
                    .put("role", m.role)
                    .put("content", m.content)
                msgsArr.put(obj)
            }
            val bodyJson = JSONObject()
                .put("model", model)
                .put("messages", msgsArr)
                .put("builderMode", builderMode.id)
                .put("systemInstruction", sessionSystemInstruction ?: settings.systemInstruction)
                .put("maxOutputTokens", settings.maxOutputTokens)
                .put("includeThoughts", settings.includeThoughts)
                .put("thinkingLevel", settings.thinkingLevel.id)
                .put("enableGoogleSearch", settings.enableGoogleSearch)
                .put("enableUrlContext", settings.enableUrlContext)
                .put("autoFallbackOnOverload", settings.autoFallbackOnOverload)
                .put("fallbackModel", settings.fallbackModel)
            if (!continueFrom.isNullOrBlank()) bodyJson.put("continueFrom", continueFrom)
            if (githubProject != null) {
                bodyJson.put("githubProject", JSONObject().put("owner", githubProject.owner).put("repo", githubProject.repo).put("branch", githubProject.branch).put("agenticToolsEnabled", githubProject.agenticToolsEnabled))
            }
            if (workspaceInitial != null) {
                val filesObj = JSONObject()
                workspaceInitial.files.forEach { (p, f) ->
                    filesObj.put(p, JSONObject().put("path", f.path).put("content", f.content).put("language", f.language))
                }
                bodyJson.put("workspaceSnapshot", JSONObject().put("files", filesObj).put("projectId", workspaceInitial.projectId ?: ""))
            }

            val req = Request.Builder()
                .url("$serverUrl/api/chat")
                .addHeader("Content-Type", "application/json")
                .apply {
                    val keys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
                    if (keys.isNotEmpty()) addHeader("x-gemini-api-key", keys.joinToString(","))
                    if (settings.githubToken.isNotBlank()) addHeader("x-github-token", settings.githubToken.trim())
                }
                .post(bodyJson.toString().toRequestBody(mediaJson))
                .build()

            val done = CompletableDeferred<Boolean>()
            val factory = EventSources.createFactory(streamClient)
            val listener = object : EventSourceListener() {
                override fun onEvent(
                    eventSource: EventSource,
                    id: String?,
                    type: String?,
                    data: String,
                ) {
                    val eventName = type ?: "message"
                    val obj = runCatching { JSONObject(data.trim()) }.getOrNull() ?: return
                    when (eventName) {
                        "delta" -> callbacks.onDelta(obj.optString("text"))
                        "thought" -> callbacks.onThought(obj.optString("text"))
                        "status" -> callbacks.onStatus(obj.optString("message"))
                        "error" -> callbacks.onError(obj.optString("message"), obj.optBoolean("retryable", true))
                        "done" -> callbacks.onFinish(
                            obj.optString("usedModel", model),
                            obj.optString("finishReason").ifBlank { null },
                        )
                    }
                }

                override fun onClosed(eventSource: EventSource) {
                    if (!done.isCompleted) done.complete(true)
                }

                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    val code = response?.code
                    val msg = if (code != null && !response.isSuccessful) {
                        "Server URL error ($code)"
                    } else {
                        "Gagal terhubung ke Server URL ($serverUrl): ${t?.message ?: "koneksi terputus"}"
                    }
                    callbacks.onError(msg, true)
                    if (!done.isCompleted) done.complete(true)
                }
            }
            val eventSource = factory.newEventSource(req, listener)
            try {
                done.await()
            } finally {
                eventSource.cancel()
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            callbacks.onError("Gagal terhubung ke Server URL ($serverUrl): ${e.message}", true)
            true
        }
    }

    private fun buildGeminiContents(messages: List<ChatMessage>, continueFrom: String?): JSONArray {
        val arr = JSONArray()
        for (m in messages) {
            val parts = JSONArray()
            if (m.content.isNotBlank()) parts.put(JSONObject().put("text", m.content))
            m.visualTarget?.let { vt ->
                parts.put(JSONObject().put("text", "\n\n[Target Elemen UI: ${vt.selector}]\n```html\n${vt.outerHtml}\n```"))
            }
            m.attachments.orEmpty().forEach { att ->
                if (att.kind == "text" && !att.textContent.isNullOrBlank()) {
                    parts.put(JSONObject().put("text", "\n\n[Attached File: ${att.name}]\n```\n${att.textContent}\n```"))
                } else if (att.mimeType.isNotBlank()) {
                    val b64 = att.data?.takeIf { it.isNotBlank() } ?: StudioRepository.readAttachmentBase64(att)
                    if (!b64.isNullOrBlank()) {
                        parts.put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject().put("mimeType", att.mimeType).put("data", b64),
                            )
                        )
                    }
                }
            }
            if (parts.length() == 0) parts.put(JSONObject().put("text", " "))
            arr.put(
                JSONObject()
                    .put("role", if (m.role == "assistant") "model" else "user")
                    .put("parts", parts)
            )
        }
        if (!continueFrom.isNullOrBlank()) {
            arr.put(
                JSONObject().put("role", "model").put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", continueFrom.takeLast(8000))),
                )
            )
            arr.put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "text",
                            "Sesi sebelumnya sempat terhenti/disimpan ke memori lokal. File workspace & progres di atas sudah tersimpan. Lanjutkan tepat dari titik terakhir hingga tuntas tanpa mengulang langkah atau teks yang sudah ditulis.",
                        )
                    ),
                )
            )
        }
        return arr
    }

    private fun buildGeminiPayload(
        contents: JSONArray,
        systemInstruction: String,
        maxOutputTokens: Int,
        includeThoughts: Boolean,
        thinkingLevel: ThinkingLevel,
        withThinkingConfig: Boolean,
        functionDeclarations: JSONArray?,
        withGoogleSearch: Boolean,
        withUrlContext: Boolean,
        withToolConfig: Boolean,
    ): JSONObject {
        val genConfig = JSONObject().put("maxOutputTokens", maxOutputTokens)
        if (withThinkingConfig) {
            val apiLevel = ModelCatalog.THINKING_LEVEL_META[thinkingLevel]?.apiValue ?: "MEDIUM"
            genConfig.put(
                "thinkingConfig",
                JSONObject()
                    .put("includeThoughts", includeThoughts && thinkingLevel != ThinkingLevel.OFF)
                    .put("thinkingLevel", apiLevel),
            )
        }
        val payload = JSONObject()
            .put("contents", contents)
            .put("generationConfig", genConfig)

        if (systemInstruction.isNotBlank()) {
            payload.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction.trim()))),
            )
        }

        val tools = JSONArray()
        val hasFn = functionDeclarations != null && functionDeclarations.length() > 0
        if (hasFn) tools.put(JSONObject().put("functionDeclarations", functionDeclarations))
        if (withGoogleSearch) tools.put(JSONObject().put("googleSearch", JSONObject()))
        if (withUrlContext) tools.put(JSONObject().put("urlContext", JSONObject()))
        if (tools.length() > 0) {
            payload.put("tools", tools)
            if (hasFn && withToolConfig && !withGoogleSearch && !withUrlContext) {
                payload.put(
                    "toolConfig",
                    JSONObject().put("functionCallingConfig", JSONObject().put("mode", "AUTO")),
                )
            }
        }
        return payload
    }

    private fun extractGrounding(candidate: JSONObject): GroundingMetadataInfo? {
        val gm = candidate.optJSONObject("groundingMetadata")
        val ucm = candidate.optJSONObject("urlContextMetadata")
        val queries = mutableListOf<String>()
        gm?.optJSONArray("webSearchQueries")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { queries.add(it) }
        }
        val sources = LinkedHashMap<String, GroundingSource>()
        gm?.optJSONArray("groundingChunks")?.let { chunks ->
            for (i in 0 until chunks.length()) {
                val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                val uri = web.optString("uri").takeIf { it.isNotBlank() } ?: continue
                sources[uri] = GroundingSource(title = web.optString("title").ifBlank { null }, uri = uri)
            }
        }
        val urls = LinkedHashMap<String, UrlContextItem>()
        val metaArr = ucm?.optJSONArray("urlMetadata") ?: ucm?.optJSONArray("url_metadata")
        metaArr?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val url = item.optString("retrievedUrl").ifBlank { item.optString("retrieved_url") }
                if (url.isNotBlank()) {
                    val st = item.optString("urlRetrievalStatus").ifBlank { item.optString("url_retrieval_status") }.ifBlank { null }
                    urls[url] = UrlContextItem(url = url, status = st)
                }
            }
        }
        if (queries.isEmpty() && sources.isEmpty() && urls.isEmpty()) return null
        return GroundingMetadataInfo(queries, sources.values.toList(), urls.values.toList())
    }

    private fun extractGeminiErrorMessage(raw: String, code: Int): String {
        runCatching {
            val msg = JSONObject(raw).optJSONObject("error")?.optString("message")
            if (!msg.isNullOrBlank()) return msg
        }
        return raw.ifBlank { "Gemini API error ($code)" }
    }

    private fun normalizeTaskStatus(raw: String): String = when (raw.trim().lowercase()) {
        "completed", "complete", "done", "finished", "success", "passed", "selesai" -> "completed"
        "in_progress", "in-progress", "inprogress", "active", "running", "working", "doing", "started" -> "in_progress"
        "failed", "fail", "error", "err", "gagal" -> "failed"
        else -> "pending"
    }

    private fun normalizePlanStatus(raw: String): String = when (raw.trim().lowercase()) {
        "ready", "done", "completed", "complete", "finished", "success" -> "ready"
        "verifying", "verify", "testing", "validation" -> "verifying"
        "building", "build", "in_progress", "in-progress", "active", "working" -> "building"
        "error", "failed", "fail" -> "error"
        else -> "planning"
    }

    private fun matchesTaskId(task: EmergentPlanTask, index: Int, rawTaskId: String): Boolean {
        val needle = rawTaskId.trim()
        if (needle.isEmpty()) return false
        if (task.id.equals(needle, ignoreCase = true)) return true
        val normTask = task.id.lowercase().replace(Regex("^(task|step|t|s)[_-]?"), "")
        val normNeedle = needle.lowercase().replace(Regex("^(task|step|t|s)[_-]?"), "")
        if (normTask.isNotEmpty() && normTask == normNeedle) return true
        val asOneBased = needle.toIntOrNull()
        if (asOneBased != null && asOneBased == index + 1) return true
        if (task.title.equals(needle, ignoreCase = true)) return true
        return false
    }

    private fun isSafetyConfirmationApproved(latestUserPrompt: String): Boolean {
        val lower = latestUserPrompt.lowercase()
        return lower.contains("ya, jalankan") ||
            lower.contains("setujui eksekusi") ||
            lower.contains("konfirmasi: ya") ||
            lower.contains("lanjutkan perintah")
    }

    private fun isHighRiskCommand(cmd: String): Boolean {
        val patterns = listOf(
            Regex("""\brm\s+-[a-z]*r[a-z]*f|\brm\s+-rf\b""", RegexOption.IGNORE_CASE),
            Regex("""\bgit\s+push\b""", RegexOption.IGNORE_CASE),
            Regex("""\b(mkfs|dd|shutdown|reboot|poweroff|chmod\s+777)\b""", RegexOption.IGNORE_CASE),
            Regex("""curl\s+[^|]*\|\s*(ba)?sh""", RegexOption.IGNORE_CASE),
        )
        return patterns.any { it.containsMatchIn(cmd) }
    }

    private suspend fun executeAgentTool(
        name: String,
        args: JSONObject,
        workspace: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        settings: AppSettings,
        latestUserPrompt: String,
        onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
        onClarification: (EmergentClarification) -> Unit,
        onPlan: (EmergentPlan) -> Unit,
        onStatus: (String) -> Unit,
    ): Pair<Boolean, JSONObject> {
        val ws = workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return try {
            // Enforce DeviceSafetyMode before destructive or shell actions
            val needsSafetyCheck = when (settings.deviceSafetyMode) {
                DeviceSafetyMode.AUTONOMOUS -> false
                DeviceSafetyMode.ALWAYS_ASK -> name in setOf("sandbox_run_command", "workspace_delete_file", "sandbox_clone_github")
                DeviceSafetyMode.HIGH_RISK_ASK -> (name == "sandbox_run_command" && isHighRiskCommand(args.optString("command"))) ||
                    (name == "workspace_delete_file" && WorkspaceEngine.normalizeWorkspacePath(args.optString("path")) in setOf("package.json", "index.html", "src/App.tsx", "vite.config.ts"))
            }
            if (needsSafetyCheck && !isSafetyConfirmationApproved(latestUserPrompt)) {
                val targetDesc = when (name) {
                    "sandbox_run_command" -> args.optString("command")
                    "workspace_delete_file" -> "Hapus file ${args.optString("path")}"
                    else -> "$name"
                }
                val clar = EmergentClarification(
                    id = "safety-${System.currentTimeMillis()}",
                    title = "Konfirmasi Keamanan Eksekusi",
                    subtitle = "Mode Keamanan (${settings.deviceSafetyMode.label}) meminta persetujuan Anda sebelum menjalankan aksi ini.",
                    recommendation = "Periksa target perintah di bawah sebelum menyetujui.",
                    questions = listOf(
                        EmergentClarificationQuestion(
                            id = "safety-approval",
                            question = "Izinkan aksi: ${targetDesc.take(120)}?",
                            type = "single",
                            allowCustomInput = false,
                            options = listOf(
                                EmergentClarificationOption("approve", "Ya, jalankan aksi ini", "Lanjutkan eksekusi agent sekarang", recommended = true),
                                EmergentClarificationOption("deny", "Batalkan", "Jangan jalankan perintah ini"),
                            ),
                        )
                    ),
                )
                onClarification(clar)
                return false to JSONObject()
                    .put("error", "Menunggu konfirmasi keamanan user ($targetDesc)")
                    .put("awaitingUserConfirmation", true)
                    .put("summary", "Butuh izin user")
            }

            when (name) {
            "emergent_ask_clarification" -> {
                val qArr = args.optJSONArray("questions") ?: JSONArray()
                val questions = (0 until minOf(qArr.length(), 5)).mapNotNull { qi ->
                    val qObj = qArr.optJSONObject(qi) ?: return@mapNotNull null
                    val qType = qObj.optString("type", "single").let { if (it == "multiple" || it == "input") it else "single" }
                    val oArr = qObj.optJSONArray("options") ?: JSONArray()
                    val opts = (0 until minOf(oArr.length(), 8)).mapNotNull { oi ->
                        val o = oArr.optJSONObject(oi) ?: return@mapNotNull null
                        EmergentClarificationOption(
                            id = o.optString("id", "opt-${qi + 1}-${oi + 1}"),
                            label = o.optString("label", "Opsi"),
                            description = o.optString("description").ifBlank { null },
                            recommended = o.optBoolean("recommended", false),
                        )
                    }
                    EmergentClarificationQuestion(
                        id = qObj.optString("id", "q-${qi + 1}"),
                        question = qObj.optString("question", "Preferensi Anda?"),
                        type = qType,
                        placeholder = qObj.optString("placeholder").ifBlank { null },
                        allowCustomInput = qObj.optBoolean("allowCustomInput", qType != "input"),
                        options = opts,
                    )
                }
                val clar = EmergentClarification(
                    id = "clarify-${System.currentTimeMillis()}",
                    title = args.optString("title", "Klarifikasi & Rekomendasi Fitur"),
                    subtitle = args.optString("subtitle").ifBlank { null },
                    recommendation = args.optString("recommendation").ifBlank { null },
                    questions = questions,
                )
                onClarification(clar)
                true to JSONObject()
                    .put("ok", true)
                    .put("awaitingUserInput", true)
                    .put("summary", "Menanyakan ${questions.size} klarifikasi interaktif")
            }

            "emergent_set_plan" -> {
                val stackArr = args.optJSONArray("stack") ?: JSONArray()
                val stack = (0 until stackArr.length()).mapNotNull { stackArr.optString(it).takeIf { s -> s.isNotBlank() } }
                val tArr = args.optJSONArray("tasks") ?: JSONArray()
                val tasks = (0 until tArr.length()).mapNotNull { i ->
                    val t = tArr.optJSONObject(i) ?: return@mapNotNull null
                    EmergentPlanTask(
                        id = t.optString("id", "task-${i + 1}").ifBlank { "task-${i + 1}" },
                        title = t.optString("title", "Step ${i + 1}"),
                        status = normalizeTaskStatus(t.optString("status", "pending")),
                        detail = t.optString("detail").ifBlank { null },
                    )
                }
                val explicitPlanStatus = args.optString("status", "building").let(::normalizePlanStatus)
                val computedStatus = if (tasks.isNotEmpty() && tasks.all { it.status == "completed" }) "ready" else explicitPlanStatus
                val plan = EmergentPlan(
                    title = args.optString("title", "Emergent Build Plan"),
                    summary = args.optString("summary", ""),
                    stack = if (stack.isNotEmpty()) stack else listOf("React", "Tailwind CSS"),
                    tasks = tasks,
                    status = computedStatus,
                    updatedAt = System.currentTimeMillis(),
                )
                onPlan(plan)
                onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, plan))
                true to JSONObject().put("ok", true).put("summary", "Plan: ${plan.title}")
            }

            "emergent_update_task" -> {
                val curPlan = ws.plan ?: return false to JSONObject().put("error", "Belum ada plan aktif.")
                val taskId = args.optString("taskId")
                val status = normalizeTaskStatus(args.optString("status", "completed"))
                val detail = args.optString("detail").ifBlank { null }
                var matchedCount = 0
                val nextTasks = curPlan.tasks.mapIndexed { idx, t ->
                    if (matchesTaskId(t, idx, taskId)) {
                        matchedCount += 1
                        t.copy(status = status, detail = detail ?: t.detail)
                    } else {
                        t
                    }
                }
                if (matchedCount == 0) {
                    val availableIds = curPlan.tasks.joinToString(", ") { "${it.id} (${it.title})" }
                    return false to JSONObject()
                        .put("error", "Task '$taskId' tidak cocok dengan daftar task aktif: $availableIds")
                        .put("summary", "Task '$taskId' tidak ditemukan")
                }
                val rawPlanStatus = args.optString("planStatus").trim()
                val nextPlanStatus = when {
                    rawPlanStatus.isNotBlank() -> normalizePlanStatus(rawPlanStatus)
                    nextTasks.all { it.status == "completed" } -> "ready"
                    nextTasks.any { it.status == "in_progress" } -> "building"
                    nextTasks.any { it.status == "failed" } -> "error"
                    else -> curPlan.status
                }
                val nextPlan = curPlan.copy(
                    tasks = nextTasks,
                    status = nextPlanStatus,
                    updatedAt = System.currentTimeMillis(),
                )
                onPlan(nextPlan)
                onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, nextPlan))
                true to JSONObject().put("ok", true).put("planStatus", nextPlanStatus).put("summary", "$taskId -> $status")
            }

            "workspace_list_files" -> {
                val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
                val query = args.optString("query").trim().lowercase()
                val baseList = (ws.vmFileTree + ws.files.keys).distinct().sorted()
                val filtered = baseList.filter { p ->
                    (dir.isEmpty() || p.startsWith(dir)) && (query.isEmpty() || p.lowercase().contains(query))
                }.take(300)
                true to JSONObject().put("files", JSONArray(filtered)).put("total", filtered.size).put("summary", "${filtered.size} file")
            }

            "workspace_file_outline" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                val content = ws.files[p]?.content
                    ?: githubProject?.let { gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken) }
                    ?: return false to JSONObject().put("error", "File tidak ditemukan: $p")
                val outline = WorkspaceToolHelpers.extractFileOutline(content, args.optString("query"))
                true to JSONObject().put("path", p).put("symbols", JSONArray(outline)).put("summary", "${outline.size} simbol")
            }

            "workspace_read_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                val full = ws.files[p]?.content
                    ?: githubProject?.let { gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken) }
                    ?: return false to JSONObject().put("error", "File tidak ditemukan: $p")
                val lines = full.split('\n')
                val s = if (args.has("startLine")) (args.optInt("startLine", 1) - 1).coerceIn(0, lines.size) else 0
                val e = if (args.has("endLine")) args.optInt("endLine", lines.size).coerceIn(s, lines.size) else lines.size
                val slice = lines.subList(s, e).joinToString("\n")
                true to JSONObject().put("path", p).put("totalLines", lines.size).put("content", slice).put("summary", "$p (${lines.size} baris)")
            }

            "workspace_read_files" -> {
                val reqArr = args.optJSONArray("files") ?: JSONArray()
                val outArr = JSONArray()
                for (i in 0 until minOf(reqArr.length(), 6)) {
                    val item = reqArr.optJSONObject(i) ?: continue
                    val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
                    val full = ws.files[p]?.content
                        ?: githubProject?.let { gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken) }
                    if (full != null) {
                        outArr.put(JSONObject().put("path", p).put("content", full.take(24_000)))
                    }
                }
                true to JSONObject().put("files", outArr).put("summary", "Dibaca ${outArr.length()} file")
            }

            "workspace_write_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                val content = args.optString("content")
                if (p.isBlank()) return false to JSONObject().put("error", "Path file wajib diisi.")
                val nextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
                onWorkspaceUpdate(nextWs)
                true to JSONObject().put("ok", true).put("path", p).put("bytes", content.length).put("summary", "Write $p")
            }

            "workspace_patch_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                val existing = ws.files[p]?.content ?: return false to JSONObject().put("error", "File $p tidak ditemukan di workspace.")
                val res = WorkspaceToolHelpers.applyPatch(
                    original = existing,
                    startLine = if (args.has("startLine")) args.optInt("startLine") else null,
                    endLine = if (args.has("endLine")) args.optInt("endLine") else null,
                    search = if (args.has("search")) args.optString("search") else null,
                    replace = args.optString("replace"),
                )
                res.fold(
                    onSuccess = { nextContent ->
                        onWorkspaceUpdate(WorkspaceEngine.upsertWorkspaceFile(ws, p, nextContent))
                        true to JSONObject().put("ok", true).put("path", p).put("summary", "Patched $p")
                    },
                    onFailure = { err ->
                        false to JSONObject().put("error", err.message ?: "Patch gagal")
                    },
                )
            }

            "workspace_delete_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                onWorkspaceUpdate(WorkspaceEngine.removeWorkspaceFile(ws, p))
                true to JSONObject().put("ok", true).put("path", p).put("summary", "Deleted $p")
            }

            "workspace_verify_project" -> {
                val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
                ws.plan?.let { curPlan ->
                    val updatedTasks = if (ok) {
                        curPlan.tasks.map { t -> if (t.status == "in_progress") t.copy(status = "completed") else t }
                    } else {
                        curPlan.tasks
                    }
                    val nextStatus = if (ok && updatedTasks.all { it.status == "completed" }) "ready" else if (ok) "verifying" else curPlan.status
                    val nextPlan = curPlan.copy(
                        tasks = updatedTasks,
                        status = nextStatus,
                        updatedAt = System.currentTimeMillis(),
                    )
                    onPlan(nextPlan)
                    onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, nextPlan))
                }
                ok to JSONObject(report).put("summary", if (ok) "Verifikasi lolos" else "Ada catatan verifikasi")
            }

            "workspace_search" -> {
                val pattern = args.optString("pattern")
                val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
                val isRegex = args.optBoolean("isRegex", false)
                val regex = if (isRegex) runCatching { Regex(pattern) }.getOrNull() else null
                val matches = JSONArray()
                ws.files.values.filter { dir.isEmpty() || it.path.startsWith(dir) }.forEach { f ->
                    f.content.split('\n').forEachIndexed { lineIdx, line ->
                        if (matches.length() >= 40) return@forEachIndexed
                        val hit = if (regex != null) regex.containsMatchIn(line) else line.contains(pattern, ignoreCase = true)
                        if (hit) {
                            matches.put(JSONObject().put("path", f.path).put("line", lineIdx + 1).put("text", line.trim().take(160)))
                        }
                    }
                }
                true to JSONObject().put("matches", matches).put("summary", "${matches.length()} hasil")
            }

            "github_list_files" -> {
                val proj = githubProject ?: return false to JSONObject().put("error", "GitHub repo belum terhubung.")
                val prefix = args.optString("prefix").trim().lowercase()
                val list = proj.treePaths.filter { prefix.isEmpty() || it.lowercase().contains(prefix) }.take(200)
                true to JSONObject().put("files", JSONArray(list)).put("summary", "${list.size} file repo")
            }

            "github_read_file" -> {
                val proj = githubProject ?: return false to JSONObject().put("error", "GitHub repo belum terhubung.")
                val p = args.optString("path")
                val content = gitHubClient.fetchRawFile(proj.owner, proj.repo, proj.branch, p, settings.githubToken)
                    ?: return false to JSONObject().put("error", "File tidak ditemukan di GitHub: $p")
                val lines = content.split('\n')
                val s = if (args.has("startLine")) (args.optInt("startLine", 1) - 1).coerceIn(0, lines.size) else 0
                val e = if (args.has("endLine")) args.optInt("endLine", lines.size).coerceIn(s, lines.size) else lines.size
                true to JSONObject().put("path", p).put("content", lines.subList(s, e).joinToString("\n")).put("totalLines", lines.size).put("summary", "$p")
            }

            "github_search_code" -> {
                val proj = githubProject ?: return false to JSONObject().put("error", "GitHub repo belum terhubung.")
                val results = gitHubClient.searchCode(proj, args.optString("query"), settings.githubToken)
                true to JSONObject().put("results", JSONArray(results)).put("summary", "${results.size} hasil")
            }

            "sandbox_clone_github" -> {
                if (settings.daytonaApiKey.isBlank()) return false to JSONObject().put("error", "DAYTONA_API_KEY belum diisi.")
                val owner = args.optString("owner").ifBlank { githubProject?.owner.orEmpty() }
                val repo = args.optString("repo").ifBlank { githubProject?.repo.orEmpty() }
                val branch = args.optString("branch").ifBlank { githubProject?.branch ?: "main" }
                onStatus("Meng-clone $owner/$repo ke Daytona VM…")
                val out = daytonaClient.cloneGitHubIntoSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    owner = owner,
                    repo = repo,
                    branch = branch,
                    githubToken = settings.githubToken,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (out.ok) {
                    var nextWs = ws.copy(
                        daytonaSandboxId = out.sandboxId,
                        vmBacked = true,
                        vmFileTree = out.allPaths,
                        vmTotalFiles = out.totalFiles,
                    )
                    out.files.forEach { (p, content) ->
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, p, content)
                    }
                    onWorkspaceUpdate(nextWs)
                }
                out.ok to JSONObject().put("ok", out.ok).put("sandboxId", out.sandboxId).put("totalFiles", out.totalFiles).put("summary", out.message ?: "Clone selesai")
            }

            "sandbox_run_command" -> {
                if (settings.daytonaApiKey.isBlank()) return false to JSONObject().put("error", "DAYTONA_API_KEY belum diisi.")
                val cmd = args.optString("command")
                onStatus("Menjalankan di Daytona VM: ${cmd.take(50)}…")
                val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
                val filesToSync = if (ws.files.isNotEmpty()) {
                    WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
                } else {
                    emptyList()
                }
                val tb = if (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty()) {
                    daytonaClient.syncFiles(
                        sandboxId = sbId,
                        files = filesToSync,
                        deletedPaths = ws.deletedPaths,
                        allowEmpty = ws.deletedPaths.isNotEmpty(),
                        projectId = ws.projectId.orEmpty(),
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                } else {
                    daytonaClient.resolveToolboxBaseUrl(sbId, settings.daytonaApiKey, settings.daytonaApiUrl)
                }
                val exec = daytonaClient.execCommand(sbId, tb, cmd, cwd = "\$HOME/adam-app", apiKey = settings.daytonaApiKey, apiUrl = settings.daytonaApiUrl)
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId, vmBacked = true))
                (exec.exitCode == 0) to JSONObject().put("exitCode", exec.exitCode).put("output", exec.output.takeLast(6000)).put("summary", "Exit ${exec.exitCode}")
            }

            "sandbox_start_preview" -> {
                if (settings.daytonaApiKey.isBlank()) return false to JSONObject().put("error", "DAYTONA_API_KEY belum diisi.")
                val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
                onStatus("Menjalankan Daytona Live Preview port $port…")
                val filesToDeploy = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
                val out = daytonaClient.deployAndPreview(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    files = filesToDeploy,
                    deletedPaths = ws.deletedPaths,
                    port = port,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (out.ok && !out.previewUrl.isNullOrBlank()) {
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = out.sandboxId,
                            daytonaPreviewUrl = out.previewUrl,
                            daytonaPreviewToken = out.previewToken,
                            selectedPort = port,
                            deployNonce = ws.deployNonce + 1,
                            vmBacked = true,
                        )
                    )
                }
                out.ok to JSONObject().put("ok", out.ok).put("previewUrl", out.previewUrl).put("output", out.output?.takeLast(4000)).put("summary", out.message ?: "Preview")
            }

                else -> false to JSONObject().put("error", "Tool tidak dikenal: $name")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val msg = t.message?.take(220) ?: "Error eksekusi tool $name"
            false to JSONObject().put("error", msg).put("summary", "Error: ${msg.take(70)}")
        }
    }

    private fun summarizeToolArgs(name: String, a: JSONObject): String = when {
        name.startsWith("sandbox_") -> a.optString("command").ifBlank { if (name == "sandbox_start_preview") "port ${a.optInt("port", 5173)}" else name }
        name == "workspace_search" -> "\"${a.optString("pattern").take(45)}\""
        name == "workspace_read_file" || name == "workspace_write_file" || name == "workspace_patch_file" || name == "workspace_delete_file" ->
            WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
        name == "emergent_update_task" -> "${a.optString("taskId")}:${a.optString("status")}"
        else -> a.optString("path").ifBlank { a.optString("title") }.ifBlank { name }
    }

    private fun buildWorkspaceDeclarations(): List<JSONObject> = listOf(
        toolDecl("emergent_ask_clarification", "Tampilkan kartu pertanyaan interaktif + rekomendasi AI.", """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"subtitle":{"type":"STRING"},"recommendation":{"type":"STRING"},"questions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"question":{"type":"STRING"},"type":{"type":"STRING"},"placeholder":{"type":"STRING"},"allowCustomInput":{"type":"BOOLEAN"},"options":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"label":{"type":"STRING"},"description":{"type":"STRING"},"recommended":{"type":"BOOLEAN"}},"required":["id","label"]}}},"required":["id","question","type"]}}},"required":["title","questions"]}"""),
        toolDecl("emergent_set_plan", "Tetapkan Blueprint Plan & daftar task di Emergent Plan Card.", """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"summary":{"type":"STRING"},"stack":{"type":"ARRAY","items":{"type":"STRING"}},"status":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"tasks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"title":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"detail":{"type":"STRING"}},"required":["id","title","status"]}}},"required":["title","summary","tasks"]}"""),
        toolDecl("emergent_update_task", "Update status satu task di Emergent Plan Card.", """{"type":"OBJECT","properties":{"taskId":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"planStatus":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"detail":{"type":"STRING"}},"required":["taskId","status"]}"""),
        toolDecl("workspace_list_files", "Daftar file di Emergent Virtual Workspace.", """{"type":"OBJECT","properties":{"dir":{"type":"STRING"},"query":{"type":"STRING"}}}"""),
        toolDecl("workspace_file_outline", "Ekstrak daftar simbol & nomor baris dari file.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"query":{"type":"STRING"}},"required":["path"]}"""),
        toolDecl("workspace_read_file", "Membaca file di workspace.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
        toolDecl("workspace_read_files", "Membaca hingga 6 file sekaligus.", """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"}},"required":["path"]}}},"required":["files"]}"""),
        toolDecl("workspace_write_file", "Menulis atau membuat file baru lengkap tanpa placeholder.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING"}},"required":["path","content"]}"""),
        toolDecl("workspace_patch_file", "Mengedit blok tertentu pada file yang sudah ada.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["path","replace"]}"""),
        toolDecl("workspace_delete_file", "Menghapus file dari workspace.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"}},"required":["path"]}"""),
        toolDecl("workspace_verify_project", "Memvalidasi entry point dan kebersihan proyek workspace.", """{"type":"OBJECT","properties":{}}"""),
        toolDecl("workspace_search", "Mencari teks/regex di file proyek.", """{"type":"OBJECT","properties":{"pattern":{"type":"STRING"},"dir":{"type":"STRING"},"isRegex":{"type":"BOOLEAN"}},"required":["pattern"]}"""),
    )

    private fun buildGitHubDeclarations(): List<JSONObject> = listOf(
        toolDecl("github_list_files", "Daftar file di GitHub repo terhubung.", """{"type":"OBJECT","properties":{"prefix":{"type":"STRING"}}}"""),
        toolDecl("github_read_file", "Membaca isi file dari GitHub repo.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
        toolDecl("github_search_code", "Mencari kode di GitHub repo terhubung.", """{"type":"OBJECT","properties":{"query":{"type":"STRING"}},"required":["query"]}"""),
    )

    private fun buildDaytonaDeclarations(): List<JSONObject> = listOf(
        toolDecl("sandbox_clone_github", "Clone repository GitHub ke Daytona VM.", """{"type":"OBJECT","properties":{"owner":{"type":"STRING"},"repo":{"type":"STRING"},"branch":{"type":"STRING"}}}"""),
        toolDecl("sandbox_run_command", "Jalankan command bash di Daytona Cloud VM.", """{"type":"OBJECT","properties":{"command":{"type":"STRING"}},"required":["command"]}"""),
        toolDecl("sandbox_start_preview", "Start dev server & preview URL di Daytona VM.", """{"type":"OBJECT","properties":{"port":{"type":"INTEGER"}}}"""),
    )

    private fun toolDecl(name: String, desc: String, paramsJson: String): JSONObject {
        return JSONObject()
            .put("name", name)
            .put("description", desc)
            .put("parameters", JSONObject(paramsJson))
    }

    // =========================================================================
    // Supporting Single-Shot Gemini Helpers
    // =========================================================================

    suspend fun countAttachmentTokensExact(
        model: String,
        attachment: Attachment,
        rawApiKeys: String,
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

        val url = "https://generativelanguage.googleapis.com/v1beta/models/${URLEncoder.encode(model, "UTF-8")}:countTokens"
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts))).toString()
        for (key in keys.take(3)) {
            val req = Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", key)
                .post(body.toRequestBody(mediaJson))
                .build()
            runCatching {
                quickClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val obj = JSONObject(resp.body?.string().orEmpty())
                        if (obj.has("totalTokens")) return@withContext obj.optInt("totalTokens")
                    }
                }
            }
        }
        null
    }

    suspend fun generateSingleTurnText(
        prompt: String,
        preferredModel: String,
        rawApiKeys: String,
        maxTokens: Int = 2048,
    ): Result<String> = withContext(Dispatchers.IO) {
        val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
        if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
        val models = listOf(preferredModel, "gemini-2.5-flash", "gemini-3.8-flash")
            .distinct()
            .filter { it.isNotBlank() }
        var lastErr = "Gagal memanggil Gemini."
        for (m in models) {
            val candidates = keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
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
                runCatching {
                    quickClient.newCall(req).execute().use { resp ->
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
                            val text = sb.toString().trim()
                            if (text.isNotEmpty()) return@withContext Result.success(text)
                        } else {
                            lastErr = extractGeminiErrorMessage(raw, resp.code)
                        }
                    }
                }.onFailure { lastErr = it.message ?: lastErr }
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }

    suspend fun enhancePrompt(
        draft: String,
        rawApiKeys: String,
        model: String,
        demoMode: Boolean = false,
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
        return generateSingleTurnText(metaPrompt, model, rawApiKeys, maxTokens = 1024)
    }

    suspend fun generateCommitMessage(
        owner: String,
        repo: String,
        branch: String,
        addedPaths: List<String>,
        modifiedPaths: List<String>,
        deletedPaths: List<String>,
        detailMode: Boolean,
        rawApiKeys: String,
        model: String,
    ): Result<String> {
        val prompt = """
Buatkan pesan commit Conventional Commits yang akurat untuk repository $owner/$repo (branch $branch).
Mode: ${if (detailMode) "Detail (1 baris judul + bullet point singkat perubahan utama)" else "Singkat (1 baris judul Conventional Commit saja, <= 72 karakter)"}.
File ditambahkan: ${addedPaths.take(15).joinToString(", ").ifBlank { "-" }}
File diubah: ${modifiedPaths.take(15).joinToString(", ").ifBlank { "-" }}
File dihapus: ${deletedPaths.take(10).joinToString(", ").ifBlank { "-" }}
Kembalikan hanya pesan commit-nya tanpa markdown fence.
""".trimIndent()
        return generateSingleTurnText(prompt, model, rawApiKeys, maxTokens = 320)
    }

    suspend fun transcribeWavAudio(wavBytes: ByteArray, rawApiKeys: String, model: String): Result<String> =
        withContext(Dispatchers.IO) {
            val keys = StudioFormatUtils.parseUniqueApiKeys(rawApiKeys)
            if (keys.isEmpty()) return@withContext Result.failure(IllegalStateException("API Key belum diisi."))
            val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
            val fallbackModels = listOf(model, "gemini-2.5-flash", "gemini-3.8-flash")
                .distinct()
                .filter { it.isNotBlank() }
            val parts = JSONArray()
                .put(JSONObject().put("text", "Transkripkan rekaman suara berikut secara akurat dalam bahasa Indonesia atau Inggris sesuai ucapan. Kembalikan HANYA teks transkrip tanpa tanda kutip atau komentar."))
                .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", b64)))
            val payload = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("maxOutputTokens", 1024))
                .toString()

            for (m in fallbackModels) {
                val candidates = keyPoolManager.buildOrderedCandidates(keys, targetModel = m)
                val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/${URLEncoder.encode(m, "UTF-8")}:generateContent"
                for (cand in candidates.take(2)) {
                    val req = Request.Builder()
                        .url(endpoint)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("x-goog-api-key", cand.key)
                        .post(payload.toRequestBody(mediaJson))
                        .build()
                    runCatching {
                        quickClient.newCall(req).execute().use { resp ->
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
                                if (raw.isNotBlank()) return@withContext Result.success(TranscriptNormalizer.normalize(raw))
                            }
                        }
                    }
                }
            }
            Result.failure(IllegalStateException("Transkripsi AI Audio gagal. Pastikan API Key valid."))
        }

    suspend fun compactContextIncremental(
        messagesToCompact: List<ChatMessage>,
        existingSummary: String?,
        model: String,
        rawApiKeys: String,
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
            val res = generateSingleTurnText(prompt, model, rawApiKeys, maxTokens = 4096)
            if (res.isFailure) return res
            runningSummary = res.getOrThrow()
        }
        return Result.success(runningSummary)
    }

    private suspend fun runDemoSseStream(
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
            val words = fullText.split(Regex("(?<=\\s+)"))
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
                callbacks.onToolEvent(
                    ToolTraceItem(
                        id = toolId,
                        name = name,
                        argsSummary = argsSummary,
                        status = "done",
                        resultSummary = resultSummary,
                        startedAt = start,
                        durationMs = System.currentTimeMillis() - start,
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
            streamChunkedText(summaryMarkdown, isThought = false)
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
                    lastUserMsg?.attachments.orEmpty().forEach { att ->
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
}
