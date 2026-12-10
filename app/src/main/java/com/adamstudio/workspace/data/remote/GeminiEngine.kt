package com.adamstudio.workspace.data.remote

import android.util.Base64
import com.adamstudio.workspace.audio.TranscriptNormalizer
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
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
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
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
    fun onGeneratedImage(mimeType: String, base64Data: String) {}
    fun onIncomplete(reason: String, retryable: Boolean) {}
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
        "1. PLANNING: Di awal pembangunan/perubahan kode BARU (ketika belum ada `[ACTIVE EMERGENT BUILD PLAN]`), panggil `emergent_set_plan`. Jika `[ACTIVE EMERGENT BUILD PLAN]` sudah ada dengan task belum `completed`, DILARANG membuat ulang plan dari nol—langsung lanjutkan task tersisa dan update statusnya memakai `emergent_update_task`.",
        "2. SCAFFOLD SEKALI (DILARANG MENULIS CONFIG SATU PER SATU):",
        "   - Untuk proyek/website baru dari nol (atau workspace belum punya package.json/config), WAJIB panggil `workspace_init_project` 1x di awal (otomatis memakai CLI resmi `npm create vite` / `create-next-app` + `npm install` jika Daytona aktif, atau scaffold instan jika lokal).",
        "   - DILARANG memanggil `workspace_write_file` satu per satu hanya untuk membuat `package.json`, `vite.config.*`, `tsconfig.json`, `tailwind.config.*`, `postcss.config.*`, atau `index.html` standar — langsung fokus membangun fitur & komponen inti di `src/`.",
        "3. INSPECT: Gunakan `workspace_list_files`, `workspace_search`, `workspace_file_outline`, dan `workspace_read_file` secara terarah.",
        "4. BUILD MODULAR: Buat & edit file fitur/komponen lewat `workspace_write_file` atau `workspace_patch_file`. Untuk app React baru gunakan entry src/App.tsx.",
        "5. PROGRESS TRACKING: Update progres setiap task via `emergent_update_task`.",
        "6. SELF-VERIFICATION: Panggil `workspace_verify_project` sebelum menulis ringkasan akhir.",
        "7. FINAL REPORT: Jangan tulis ulang semua kode ke chat; berikan ringkasan elegan fitur, file, hasil verifikasi, dan saran lanjutan.",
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

        val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
        if (apiKeys.isEmpty()) {
            callbacks.onError("Gemini API Key belum diisi. Tambahkan di Settings atau aktifkan Demo Mode.", false)
            return@withContext
        }

        val isEmergent = builderMode == BuilderMode.EMERGENT
        var currentWorkspace = workspaceInitial ?: if (isEmergent) WorkspaceEngine.createEmptyWorkspace() else null
        val daytonaActive = !settings.daytonaApiKey.isBlank()
        val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled
        val attachmentFiles = collectTextAttachmentsMap(messages)
        val hasLargeAttachment = attachmentFiles.values.any { text ->
            text.length > 3500 || text.count { it == '\n' } > 80
        }
        val hasWorkspaceContext = currentWorkspace != null && (
            currentWorkspace.files.isNotEmpty() ||
                currentWorkspace.vmFileTree.isNotEmpty() ||
                !currentWorkspace.daytonaSandboxId.isNullOrBlank()
            )
        val hasCodeIntelTools = isEmergent || hasGitHubTools || hasWorkspaceContext || hasLargeAttachment

        val activeDeclarations = JSONArray().apply {
            if (hasCodeIntelTools) buildCodeIntelDeclarations().forEach { put(it) }
            if (hasGitHubTools) buildGitHubDeclarations().forEach { put(it) }
            if (isEmergent) buildWorkspaceDeclarations().forEach { put(it) }
            if (isEmergent && daytonaActive) buildDaytonaDeclarations().forEach { put(it) }
        }

        val daytonaHint = if (isEmergent && daytonaActive) {
            "[DAYTONA CLOUD SANDBOX AKTIF]\nTool sandbox_run_command, sandbox_start_preview, dan sandbox_clone_github tersedia."
        } else {
            ""
        }

        val codeIntelHint = if (hasCodeIntelTools) {
            listOf(
                "[FAST CODE INTELLIGENCE AKTIF — BERLAKU DI MODE CHAT & EMERGENT]",
                "- Gunakan `code_locate` untuk langsung menemukan posisi simbol (Lstart-Lend), baris kode, & nama file di repo/workspace/VM/lampiran besar dalam 1 langkah.",
                "- Gunakan `code_outline` untuk memetakan struktur fungsi/class beserta nomor barisnya sebelum membaca file ribuan baris.",
                "- Gunakan `code_read_lines(path, startLine, endLine)` (atau `workspace_read_file` / `github_read_file`) yang mengembalikan baris bernomor (`NNN| `) agar kamu tidak membaca ulang ribuan baris yang tidak relevan.",
            ).joinToString("\n")
        } else {
            ""
        }

        val latestUserPrompt = messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val isResumeTurn = !continueFrom.isNullOrBlank() || isContinuationUserText(latestUserPrompt)
        val explicitResetRequested = isExplicitPlanResetText(latestUserPrompt)
        val activePlanHint = if (isEmergent) {
            buildActivePlanSystemSection(
                plan = currentWorkspace?.plan,
                workspace = currentWorkspace,
                isResumeTurn = isResumeTurn,
            )
        } else {
            ""
        }

        val preFlightHints = if (hasCodeIntelTools && latestUserPrompt.isNotBlank() && !isResumeTurn) {
            buildPreFlightCodeHints(
                prompt = latestUserPrompt,
                workspace = currentWorkspace,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
            )
        } else {
            ""
        }

        val sysPrompt = listOfNotNull(
            universalMasterSkill,
            if (isEmergent) emergentAgentSkill else null,
            activePlanHint.ifBlank { null },
            codeIntelHint.ifBlank { null },
            daytonaHint.ifBlank { null },
            sessionSystemInstruction?.takeIf { it.isNotBlank() } ?: settings.systemInstruction.takeIf { it.isNotBlank() },
            gitHubClient.buildProjectSystemSection(githubProject).ifBlank { null },
            preFlightHints.ifBlank { null },
        ).joinToString("\n\n")

        val workingContents = buildGeminiContents(messages, continueFrom)
        val declarationsEnabled = activeDeclarations.length() > 0

        val readOnlyTools = setOf(
            "code_locate", "code_outline", "code_read_lines",
            "workspace_list_files", "workspace_search", "workspace_read_file",
            "workspace_read_files", "workspace_file_outline",
            "github_list_files", "github_search_code", "github_read_file",
        )
        val mutatingTools = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_patch_file", "workspace_delete_file",
            "sandbox_clone_github", "sandbox_run_command",
        )
        val readCache = HashMap<String, JSONObject>()
        var clarificationEmitted = false
        var wroteFilesInRun = false
        var activeModel = model.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isEmergent) 28 else if (declarationsEnabled) 14 else 8
        var finalFinishReason: String? = null
        var hitMaxRounds = false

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

                val targetDiffPath = if (fc.name == "workspace_write_file" || fc.name == "workspace_patch_file") {
                    WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                } else {
                    ""
                }
                val prevFileContent = if (targetDiffPath.isNotBlank()) {
                    currentWorkspace?.files?.get(targetDiffPath)?.content
                } else {
                    null
                }

                val cacheKey = "${fc.name}::${fc.args}"
                val startedAt = System.currentTimeMillis()
                val execOutput: Pair<Boolean, JSONObject> = if (readOnlyTools.contains(fc.name) && readCache.containsKey(cacheKey)) {
                    true to readCache[cacheKey]!!
                } else {
                    executeAgentTool(
                        name = fc.name,
                        args = fc.args,
                        workspace = currentWorkspace,
                        githubProject = githubProject,
                        attachmentFiles = attachmentFiles,
                        settings = settings,
                        latestUserPrompt = latestUserPrompt,
                        isResumeTurn = isResumeTurn,
                        explicitResetRequested = explicitResetRequested,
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

                if (execOutput.first && (fc.name == "workspace_init_project" || fc.name == "workspace_write_file" || fc.name == "workspace_patch_file")) {
                    wroteFilesInRun = true
                }
                if (readOnlyTools.contains(fc.name) && execOutput.first) {
                    readCache[cacheKey] = execOutput.second
                }
                if (mutatingTools.contains(fc.name)) {
                    readCache.clear()
                }

                val unifiedDiff = if (execOutput.first && targetDiffPath.isNotBlank()) {
                    val nextContent = currentWorkspace?.files?.get(targetDiffPath)?.content
                    if (nextContent != null && nextContent != prevFileContent) {
                        WorkspaceGitEngine.generateUnifiedFileDiff(
                            path = targetDiffPath,
                            originalText = prevFileContent.orEmpty(),
                            modifiedText = nextContent,
                            status = if (prevFileContent == null) "added" else "modified",
                            maxDisplayLines = 70,
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }

                val duration = System.currentTimeMillis() - startedAt
                val summaryText = execOutput.second.optString("summary")
                    .ifBlank { if (execOutput.first) "Selesai" else execOutput.second.optString("error", "Gagal") }
                trace = trace.copy(
                    status = if (execOutput.first) "done" else "error",
                    resultSummary = summaryText.take(140),
                    durationMs = duration,
                    diffLines = unifiedDiff?.diffLines?.takeIf { it.isNotEmpty() },
                    diffAdded = unifiedDiff?.addedLines ?: 0,
                    diffRemoved = unifiedDiff?.removedLines ?: 0,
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
            if (round == maxRounds - 1) {
                hitMaxRounds = true
            }
        }

        val currentWsSnapshot = currentWorkspace
        val currentPlanSnapshot = currentWsSnapshot?.plan
        if (!clarificationEmitted && currentPlanSnapshot != null && currentPlanSnapshot.tasks.isNotEmpty()) {
            val allCompleted = currentPlanSnapshot.tasks.all { it.status == "completed" }
            val reconciledTasks = if (!allCompleted && wroteFilesInRun && !hitMaxRounds && finalFinishReason == "STOP") {
                val activeOnlyOneOrLast = currentPlanSnapshot.tasks.count { it.status == "in_progress" } == 1 &&
                    currentPlanSnapshot.tasks.none { it.status == "pending" }
                if (activeOnlyOneOrLast) {
                    currentPlanSnapshot.tasks.map { t ->
                        if (t.status == "in_progress") t.copy(status = "completed") else t
                    }
                } else {
                    currentPlanSnapshot.tasks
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

        val finalPlan = currentWorkspace?.plan
        val incompleteTaskCount = finalPlan?.tasks?.count { it.status == "pending" || it.status == "in_progress" } ?: 0
        val doneTaskCount = finalPlan?.tasks?.count { it.status == "completed" } ?: 0
        val totalTaskCount = finalPlan?.tasks?.size ?: 0
        val incompleteInfo: Pair<String, Boolean>? = when {
            clarificationEmitted -> null
            hitMaxRounds -> {
                val progressHint = if (totalTaskCount > 0) " (progres $doneTaskCount/$totalTaskCount tahap)" else ""
                "Batas $maxRounds langkah agent tercapai$progressHint — siap dilanjutkan." to true
            }
            finalFinishReason.equals("MAX_TOKENS", ignoreCase = true) -> {
                val progressHint = if (totalTaskCount > 0) " pada $doneTaskCount/$totalTaskCount tahap" else ""
                "Respons mencapai batas panjang token$progressHint — siap dilanjutkan." to true
            }
            finalFinishReason == null -> {
                val progressHint = if (totalTaskCount > 0) " pada $doneTaskCount/$totalTaskCount tahap" else ""
                "Stream berhenti sebelum selesai$progressHint — siap dilanjutkan." to true
            }
            isEmergent && totalTaskCount > 0 && incompleteTaskCount > 0 -> {
                "Eksekusi berhenti pada $doneTaskCount/$totalTaskCount tahap Emergent Build Plan — siap dilanjutkan." to false
            }
            else -> null
        }

        if (incompleteInfo != null) {
            callbacks.onIncomplete(incompleteInfo.first, incompleteInfo.second)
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
                    responseImageOutput = currentModel.contains("image", ignoreCase = true),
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
                                        val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                                        val inlineMime = inlineData?.optString("mimeType")
                                            ?.ifBlank { inlineData.optString("mime_type") }
                                            .orEmpty()
                                        val inlineB64 = inlineData?.optString("data").orEmpty()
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
                                            !isThought && inlineMime.startsWith("image/", ignoreCase = true) && inlineB64.isNotBlank() -> {
                                                modelParts.put(part)
                                                callbacks.onGeneratedImage(inlineMime, inlineB64)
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
                            "Sesi sebelumnya sempat terhenti/disimpan ke memori lokal. File workspace, Emergent Build Plan, & progres di atas sudah tersimpan. Lanjutkan tepat dari task/tahap terakhir yang belum selesai hingga tuntas memakai `emergent_update_task` tanpa membuat ulang `emergent_set_plan` dari nol dan tanpa mengulang langkah atau teks yang sudah selesai.",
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
        responseImageOutput: Boolean = false,
    ): JSONObject {
        val genConfig = JSONObject().put("maxOutputTokens", maxOutputTokens)
        if (responseImageOutput) {
            genConfig.put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
        }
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

    private fun isContinuationUserText(raw: String): Boolean {
        val cleaned = raw.trim().lowercase().trimEnd('.', '!', '?', ',')
        if (cleaned.isEmpty()) return false
        return cleaned in setOf(
            "continue", "please continue", "continue please", "go on", "keep going", "resume",
            "lanjut", "lanjutkan", "lanjutin", "teruskan", "silakan lanjut", "tolong lanjutkan",
            "gas lanjut", "lanjutkan saja", "lanjut dari terakhir", "continue building",
        ) || Regex("^(continue|lanjut|lanjutkan|resume)(\\s+(tahap|step|task|bagian|fase)\\s*\\d+.*)?$").matches(cleaned)
    }

    private fun isExplicitPlanResetText(raw: String): Boolean {
        return Regex(
            "\\b(reset\\s+plan|buat\\s+ulang\\s+dari\\s+(awal|nol)|mulai\\s+dari\\s+(awal|nol)|start\\s+over|ulang\\s+dari\\s+awal)\\b",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(raw)
    }

    private fun buildActivePlanSystemSection(
        plan: EmergentPlan?,
        workspace: VirtualWorkspace?,
        isResumeTurn: Boolean,
    ): String {
        if (plan == null) return ""
        val doneCount = plan.tasks.count { it.status == "completed" }
        val totalCount = plan.tasks.size
        val hasRemaining = plan.tasks.any { it.status != "completed" }
        val fileList = workspace?.files?.keys?.sorted().orEmpty()
        return buildString {
            if (hasRemaining) {
                appendLine("[ACTIVE EMERGENT BUILD PLAN — WAJIB DILANJUTKAN, DILARANG BUAT ULANG DARI NOL]")
            } else {
                appendLine("[EXISTING EMERGENT BUILD PLAN — SELESAI ($doneCount/$totalCount)]")
            }
            appendLine("Judul: ${plan.title}")
            appendLine("Status Plan: ${plan.status} | Progres: $doneCount/$totalCount tugas selesai")
            if (plan.stack.isNotEmpty()) {
                appendLine("Stack: ${plan.stack.joinToString(", ")}")
            }
            appendLine("Daftar Task (pakai `taskId` persis di bawah saat memanggil `emergent_update_task`):")
            plan.tasks.forEachIndexed { idx, t ->
                val detailSuffix = t.detail?.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                appendLine("${idx + 1}. [${t.status}] taskId=\"${t.id}\" | ${t.title}$detailSuffix")
            }
            if (fileList.isNotEmpty()) {
                appendLine("File Workspace Saat Ini (${fileList.size}): ${fileList.take(40).joinToString(", ")}")
            }
            if (hasRemaining) {
                appendLine("ATURAN LANJUTAN WAJIB:")
                appendLine("- Tahap yang sudah `[completed]` SUDAH SELESAI dan tersimpan di workspace. JANGAN mengulang atau me-reset task yang sudah `[completed]`.")
                appendLine("- DILARANG memanggil `emergent_set_plan` untuk membuat blueprint baru dari awal selama task di atas masih berjalan.")
                if (isResumeTurn) {
                    appendLine("- User sedang meminta MELANJUTKAN sesi sebelumnya: langsung kerjakan task `[in_progress]` atau `[pending]` berikutnya dan update via `emergent_update_task(taskId=\"...\", status=\"...\")`.")
                }
            } else {
                appendLine("- Jika user meminta modifikasi/fitur tambahan di proyek ini, kamu boleh memanggil `emergent_set_plan` dengan `mode=\"merge\"` agar riwayat tahap sebelumnya tetap terjaga.")
            }
        }.trim()
    }

    private fun mergePlanPreservingProgress(
        prevPlan: EmergentPlan,
        incomingTitle: String,
        incomingSummary: String,
        incomingStack: List<String>,
        incomingTasks: List<EmergentPlanTask>,
        explicitPlanStatus: String,
        isResumeTurn: Boolean,
    ): EmergentPlan {
        fun normTitle(s: String): String = s.trim().lowercase().replace(Regex("\\s+"), " ")
        val prevById = prevPlan.tasks.associateBy { it.id.lowercase() }
        val prevByTitle = prevPlan.tasks.associateBy { normTitle(it.title) }
        val prevHasIncomplete = prevPlan.tasks.any { it.status != "completed" }

        // Match incoming tasks with existing tasks so completed stages can never be downgraded
        val matchedPrevIds = mutableSetOf<String>()
        val mergedFromIncoming = incomingTasks.map { inc ->
            val prevMatch = prevById[inc.id.lowercase()] ?: prevByTitle[normTitle(inc.title)]
            if (prevMatch != null) {
                matchedPrevIds.add(prevMatch.id)
                if (prevMatch.status == "completed") {
                    prevMatch.copy(
                        detail = inc.detail?.takeIf { it.isNotBlank() } ?: prevMatch.detail,
                    )
                } else {
                    inc.copy(
                        id = prevMatch.id,
                        detail = inc.detail?.takeIf { it.isNotBlank() } ?: prevMatch.detail,
                    )
                }
            } else {
                inc
            }
        }

        // If AI rewrote remaining steps or emitted unaligned tasks while resuming an incomplete plan,
        // keep all existing completed tasks (and unfinished previous tasks if zero overlap on resume).
        val unmappedCompletedPrev = prevPlan.tasks.filter { it.status == "completed" && it.id !in matchedPrevIds }
        val finalTasks = when {
            isResumeTurn && prevHasIncomplete && matchedPrevIds.isEmpty() -> {
                val existingIds = prevPlan.tasks.map { it.id.lowercase() }.toSet()
                val existingTitles = prevPlan.tasks.map { normTitle(it.title) }.toSet()
                val extraNew = incomingTasks.filter {
                    it.id.lowercase() !in existingIds && normTitle(it.title) !in existingTitles
                }
                if (incomingTasks.size <= prevPlan.tasks.count { it.status != "completed" }) {
                    unmappedCompletedPrev + mergedFromIncoming
                } else {
                    prevPlan.tasks + extraNew
                }
            }
            unmappedCompletedPrev.isNotEmpty() -> unmappedCompletedPrev + mergedFromIncoming
            else -> mergedFromIncoming
        }

        val computedStatus = when {
            finalTasks.isNotEmpty() && finalTasks.all { it.status == "completed" } -> "ready"
            finalTasks.any { it.status == "in_progress" } -> "building"
            finalTasks.any { it.status == "failed" } && finalTasks.none { it.status == "in_progress" } -> "error"
            else -> explicitPlanStatus
        }

        return EmergentPlan(
            title = prevPlan.title.ifBlank { incomingTitle },
            summary = incomingSummary.ifBlank { prevPlan.summary },
            stack = if (incomingStack.isNotEmpty()) incomingStack else prevPlan.stack,
            tasks = finalTasks,
            status = computedStatus,
            updatedAt = System.currentTimeMillis(),
        )
    }

    private suspend fun executeAgentTool(
        name: String,
        args: JSONObject,
        workspace: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        attachmentFiles: Map<String, String> = emptyMap(),
        settings: AppSettings,
        latestUserPrompt: String,
        isResumeTurn: Boolean,
        explicitResetRequested: Boolean,
        onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
        onClarification: (EmergentClarification) -> Unit,
        onPlan: (EmergentPlan) -> Unit,
        onStatus: (String) -> Unit,
    ): Pair<Boolean, JSONObject> {
        val ws = workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return try {
            when (name) {
            "code_locate" -> {
                val query = args.optString("query")
                val dir = WorkspaceEngine.normalizeWorkspacePath(args.optString("dir"))
                val kind = args.optString("kind", "all").ifBlank { "all" }
                val isRegex = args.optBoolean("isRegex", false)
                val includeSnippet = args.optBoolean("includeSnippet", true)
                locateCodeUnified(
                    query = query,
                    dir = dir,
                    kind = kind,
                    isRegex = isRegex,
                    includeSnippet = includeSnippet,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            }

            "code_outline" -> {
                val rawPath = args.optString("path")
                val query = args.optString("query")
                outlineFileUnified(
                    rawPath = rawPath,
                    query = query,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            }

            "code_read_lines" -> {
                val rawPath = args.optString("path")
                val startLine = if (args.has("startLine")) args.optInt("startLine") else null
                val endLine = if (args.has("endLine")) args.optInt("endLine") else null
                readLinesUnified(
                    rawPath = rawPath,
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            }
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
                val incomingTitle = args.optString("title", "Emergent Build Plan")
                val incomingSummary = args.optString("summary", "")
                val explicitPlanStatus = args.optString("status", "building").let(::normalizePlanStatus)
                val modeArg = args.optString("mode").trim().lowercase()
                val prevPlan = ws.plan
                val prevHasCompleted = prevPlan != null && prevPlan.tasks.any { it.status == "completed" }
                val prevHasIncomplete = prevPlan != null && prevPlan.tasks.any { it.status != "completed" }
                val shouldMergePreserve = prevPlan != null &&
                    !explicitResetRequested &&
                    modeArg != "replace" &&
                    (modeArg == "merge" || (prevHasCompleted && (isResumeTurn || prevHasIncomplete)))

                val plan = if (shouldMergePreserve && prevPlan != null) {
                    mergePlanPreservingProgress(
                        prevPlan = prevPlan,
                        incomingTitle = incomingTitle,
                        incomingSummary = incomingSummary,
                        incomingStack = stack,
                        incomingTasks = tasks,
                        explicitPlanStatus = explicitPlanStatus,
                        isResumeTurn = isResumeTurn,
                    )
                } else {
                    val computedStatus = if (tasks.isNotEmpty() && tasks.all { it.status == "completed" }) "ready" else explicitPlanStatus
                    EmergentPlan(
                        title = incomingTitle,
                        summary = incomingSummary,
                        stack = if (stack.isNotEmpty()) stack else listOf("React", "Tailwind CSS"),
                        tasks = tasks,
                        status = computedStatus,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
                onPlan(plan)
                onWorkspaceUpdate(WorkspaceEngine.updateWorkspacePlan(ws, plan))
                val respObj = JSONObject()
                    .put("ok", true)
                    .put("summary", if (shouldMergePreserve) "Plan dilanjutkan: ${plan.title}" else "Plan: ${plan.title}")
                if (shouldMergePreserve) {
                    respObj.put("mergedWithExistingPlan", true)
                    respObj.put(
                        "note",
                        "Progres task yang sudah completed tetap dipertahankan. Gunakan emergent_update_task dengan taskId aktif berikut: ${
                            plan.tasks.joinToString(", ") { "${it.id}(${it.status})" }
                        }",
                    )
                }
                true to respObj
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
                outlineFileUnified(
                    rawPath = args.optString("path"),
                    query = args.optString("query"),
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            }

            "workspace_read_file" -> {
                val startLine = if (args.has("startLine")) args.optInt("startLine") else null
                val endLine = if (args.has("endLine")) args.optInt("endLine") else null
                readLinesUnified(
                    rawPath = args.optString("path"),
                    startLine = startLine,
                    endLine = endLine,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
            }

            "workspace_read_files" -> {
                val reqArr = args.optJSONArray("files") ?: JSONArray()
                val outArr = JSONArray()
                for (i in 0 until minOf(reqArr.length(), 6)) {
                    val item = reqArr.optJSONObject(i) ?: continue
                    val rawP = item.optString("path")
                    val startLine = if (item.has("startLine")) item.optInt("startLine") else null
                    val endLine = if (item.has("endLine")) item.optInt("endLine") else null
                    val (ok, obj) = readLinesUnified(
                        rawPath = rawP,
                        startLine = startLine,
                        endLine = endLine,
                        ws = ws,
                        attachmentFiles = attachmentFiles,
                        githubProject = githubProject,
                        settings = settings,
                        maxChars = 14_000,
                        maxDefaultLines = 180,
                    )
                    if (ok) outArr.put(obj)
                }
                true to JSONObject().put("files", outArr).put("summary", "Dibaca ${outArr.length()} file")
            }

            "workspace_init_project" -> {
                val template = args.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
                val projectTitle = args.optString("projectTitle").ifBlank { ws.plan?.title }
                val depsArr = args.optJSONArray("extraDependencies")
                val extraDeps = if (depsArr != null) {
                    (0 until depsArr.length()).mapNotNull { depsArr.optString(it).takeIf { s -> s.isNotBlank() } }
                } else {
                    emptyList()
                }
                val installDeps = args.optBoolean("installDeps", true)
                val overwrite = args.optBoolean("overwrite", false)

                if (settings.daytonaApiKey.isNotBlank() && template.lowercase() !in setOf("static-html", "html", "vanilla")) {
                    onStatus("Scaffolding $template via CLI & npm di Daytona VM…")
                    val cliOut = daytonaClient.initTemplateInSandbox(
                        sandboxId = ws.daytonaSandboxId,
                        projectId = ws.projectId.orEmpty(),
                        template = template,
                        projectTitle = projectTitle,
                        port = ws.selectedPort,
                        extraDependencies = extraDeps,
                        installDeps = installDeps,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    if (cliOut.ok && cliOut.files.isNotEmpty()) {
                        var nextWs = ws.copy(
                            daytonaSandboxId = cliOut.sandboxId,
                            vmBacked = true,
                            vmFileTree = cliOut.allPaths,
                            vmTotalFiles = cliOut.totalFiles,
                        )
                        val syncedPaths = mutableListOf<String>()
                        cliOut.files.forEach { (p, content) ->
                            val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                            if (clean.isNotBlank() && (overwrite || !nextWs.files.containsKey(clean))) {
                                nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                                syncedPaths.add(clean)
                            }
                        }
                        onWorkspaceUpdate(nextWs)
                        return true to JSONObject()
                            .put("ok", true)
                            .put("mode", "daytona-cli")
                            .put("template", template)
                            .put("files", JSONArray(syncedPaths))
                            .put("totalVmFiles", cliOut.totalFiles)
                            .put("summary", cliOut.message ?: "Scaffolded $template (${syncedPaths.size} file)")
                    }
                }

                val (nextWs, addedPaths) = WorkspaceEngine.initProjectTemplate(
                    ws = ws,
                    template = template,
                    projectTitle = projectTitle,
                    port = ws.selectedPort,
                    extraDependencies = extraDeps,
                    overwrite = overwrite,
                )
                onWorkspaceUpdate(nextWs)
                true to JSONObject()
                    .put("ok", true)
                    .put("mode", "instant-template")
                    .put("template", template)
                    .put("files", JSONArray(addedPaths))
                    .put("summary", "Init $template (${addedPaths.size} file)")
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
                locateCodeUnified(
                    query = pattern,
                    dir = dir,
                    kind = "all",
                    isRegex = isRegex,
                    includeSnippet = true,
                    ws = ws,
                    attachmentFiles = attachmentFiles,
                    githubProject = githubProject,
                    settings = settings,
                )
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
                val startLine = if (args.has("startLine")) args.optInt("startLine") else null
                val endLine = if (args.has("endLine")) args.optInt("endLine") else null
                val slice = WorkspaceToolHelpers.formatLineNumberedSlice(content, startLine, endLine)
                val out = JSONObject()
                    .put("path", p)
                    .put("startLine", slice.startLine)
                    .put("endLine", slice.endLine)
                    .put("totalLines", slice.totalLines)
                    .put("truncated", slice.truncated)
                    .put("content", slice.content)
                    .put("summary", "$p (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
                if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
                true to out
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
                var nextWs = ws.copy(daytonaSandboxId = sbId, vmBacked = true)
                var pulledCount = 0
                if (exec.exitCode == 0) {
                    daytonaClient.pullTreeAndFiles(
                        sandboxId = sbId,
                        toolboxBaseUrl = exec.toolboxBaseUrl,
                        maxFiles = 45,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).onSuccess { (allPaths, pulledFiles) ->
                        nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                        for ((p, content) in pulledFiles) {
                            val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                            if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                                nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                                pulledCount += 1
                            }
                        }
                    }
                }
                onWorkspaceUpdate(nextWs)
                (exec.exitCode == 0) to JSONObject()
                    .put("exitCode", exec.exitCode)
                    .put("syncedFromVm", pulledCount)
                    .put("output", exec.output.takeLast(6000))
                    .put("summary", if (pulledCount > 0) "Exit ${exec.exitCode} (+$pulledCount file sync)" else "Exit ${exec.exitCode}")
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

    private fun collectTextAttachmentsMap(messages: List<ChatMessage>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (m in messages) {
            m.attachments.orEmpty().forEach { att ->
                if (att.kind == "text" && !att.textContent.isNullOrBlank()) {
                    val rawName = att.name.trim()
                    if (rawName.isNotEmpty()) {
                        map[rawName] = att.textContent
                        val norm = WorkspaceEngine.normalizeWorkspacePath(rawName)
                        if (norm.isNotEmpty()) map[norm] = att.textContent
                    }
                }
            }
        }
        return map
    }

    private fun buildCombinedInMemoryFileMap(
        ws: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        attachmentFiles: Map<String, String>,
    ): Map<String, String> {
        val combined = LinkedHashMap<String, String>()
        attachmentFiles.forEach { (k, v) -> combined[k] = v }
        githubProject?.pinnedFiles?.forEach { pf ->
            if (pf.content.isNotBlank()) combined[WorkspaceEngine.normalizeWorkspacePath(pf.path)] = pf.content
        }
        githubProject?.let { proj ->
            gitHubClient.getCachedFilesForRepo(proj.owner, proj.repo, proj.branch).forEach { (p, txt) ->
                combined[WorkspaceEngine.normalizeWorkspacePath(p)] = txt
            }
        }
        ws?.files?.forEach { (p, wf) ->
            combined[WorkspaceEngine.normalizeWorkspacePath(p)] = wf.content
        }
        return combined
    }

    private suspend fun buildPreFlightCodeHints(
        prompt: String,
        workspace: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        attachmentFiles: Map<String, String>,
        settings: AppSettings,
    ): String {
        val candidates = WorkspaceToolHelpers.extractPreFlightQueryCandidates(prompt)
        if (candidates.isEmpty()) return ""
        val inMemory = buildCombinedInMemoryFileMap(workspace, githubProject, attachmentFiles)
        val treePaths = ((workspace?.vmFileTree.orEmpty()) + (githubProject?.treePaths.orEmpty())).distinct()
        val symbolLines = linkedSetOf<String>()
        val hitLines = linkedSetOf<String>()
        val fileLines = linkedSetOf<String>()

        withTimeoutOrNull(1800L) {
            for (cand in candidates.take(3)) {
                val localRep = WorkspaceToolHelpers.locateInFiles(
                    query = cand,
                    files = inMemory,
                    treePaths = treePaths,
                    kind = "all",
                    maxHits = 6,
                )
                localRep.symbolHits.take(4).forEach { sp ->
                    symbolLines.add("- ${sp.path}:L${sp.startLine}-L${sp.endLine} (${sp.kind} ${sp.name})")
                }
                localRep.lineHits.take(4).forEach { h ->
                    val enc = h.enclosingSymbol?.let { " di $it" }.orEmpty()
                    hitLines.add("- ${h.path}:L${h.line}$enc")
                }
                localRep.fileHits.take(4).forEach { f ->
                    fileLines.add("- $f")
                }
            }

            val sbId = workspace?.daytonaSandboxId
            val vmHasMore = !sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank() &&
                (workspace.vmFileTree.size > workspace.files.size || symbolLines.isEmpty())
            if (vmHasMore && sbId != null) {
                for (cand in candidates.take(2)) {
                    daytonaClient.locateCodeInSandbox(
                        sandboxId = sbId,
                        query = cand,
                        kind = "all",
                        includeSnippet = false,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).onSuccess { rawJson ->
                        runCatching {
                            val obj = JSONObject(rawJson)
                            val syms = obj.optJSONArray("symbolHits") ?: JSONArray()
                            for (i in 0 until minOf(syms.length(), 4)) {
                                val s = syms.optJSONObject(i) ?: continue
                                symbolLines.add(
                                    "- ${s.optString("path")}:L${s.optInt("startLine")}-L${s.optInt("endLine")} (${s.optString("kind")} ${s.optString("name")})"
                                )
                            }
                            val lh = obj.optJSONArray("lineHits") ?: JSONArray()
                            for (i in 0 until minOf(lh.length(), 4)) {
                                val h = lh.optJSONObject(i) ?: continue
                                val enc = h.optString("enclosingSymbol").takeIf { it.isNotBlank() }?.let { " di $it" }.orEmpty()
                                hitLines.add("- ${h.optString("path")}:L${h.optInt("line")}$enc")
                            }
                        }
                    }
                }
            }
        }

        if (symbolLines.isEmpty() && hitLines.isEmpty() && fileLines.isEmpty()) return ""
        return buildString {
            appendLine("[PRE-FLIGHT CODE LOCATION HINTS — LOKASI BARIS TERVERIFIKASI]")
            appendLine("Kandidat simbol/file terdeteksi dari pertanyaan user: ${candidates.joinToString(", ")}")
            if (symbolLines.isNotEmpty()) {
                appendLine("Simbol:")
                symbolLines.take(8).forEach { appendLine(it) }
            }
            if (hitLines.isNotEmpty()) {
                appendLine("Baris cocok:")
                hitLines.take(8).forEach { appendLine(it) }
            }
            if (fileLines.isNotEmpty()) {
                appendLine("File kandidat:")
                fileLines.take(6).forEach { appendLine(it) }
            }
            appendLine("Langsung baca rentang baris terkait memakai `code_read_lines(path, startLine, endLine)` atau `code_outline(path)`.")
        }.trim()
    }

    private suspend fun locateCodeUnified(
        query: String,
        dir: String,
        kind: String,
        isRegex: Boolean,
        includeSnippet: Boolean,
        ws: VirtualWorkspace,
        attachmentFiles: Map<String, String>,
        githubProject: GitHubProjectContext?,
        settings: AppSettings,
    ): Pair<Boolean, JSONObject> {
        val q = query.trim()
        if (q.isEmpty()) return false to JSONObject().put("error", "Parameter query wajib diisi.")

        val combined = buildCombinedInMemoryFileMap(ws, githubProject, attachmentFiles)
        val treePaths = (ws.vmFileTree + githubProject?.treePaths.orEmpty()).distinct()
        val localRep = WorkspaceToolHelpers.locateInFiles(
            query = q,
            files = combined,
            treePaths = treePaths,
            dir = dir,
            kind = kind,
            isRegex = isRegex,
            maxHits = 24,
        )

        val symSeen = LinkedHashSet<String>()
        val symArr = JSONArray()
        fun addSym(path: String, name: String, symKind: String, signature: String, startLine: Int, endLine: Int) {
            val key = "$path::$name::$startLine"
            if (symSeen.add(key) && symArr.length() < 30) {
                symArr.put(
                    JSONObject()
                        .put("path", path)
                        .put("name", name)
                        .put("kind", symKind)
                        .put("signature", signature)
                        .put("startLine", startLine)
                        .put("endLine", endLine)
                )
            }
        }
        localRep.symbolHits.forEach { sp -> addSym(sp.path, sp.name, sp.kind, sp.signature, sp.startLine, sp.endLine) }

        val lineSeen = LinkedHashSet<String>()
        val lineArr = JSONArray()
        fun addLineHit(path: String, line: Int, enclosing: String?, snippet: String?) {
            val key = "$path::$line"
            if (lineSeen.add(key) && lineArr.length() < 30) {
                val obj = JSONObject().put("path", path).put("line", line)
                if (!enclosing.isNullOrBlank()) obj.put("enclosingSymbol", enclosing)
                if (includeSnippet && !snippet.isNullOrBlank()) obj.put("snippet", snippet)
                lineArr.put(obj)
            }
        }
        localRep.lineHits.forEach { h -> addLineHit(h.path, h.line, h.enclosingSymbol, if (includeSnippet) h.snippet else null) }

        val fileSeen = LinkedHashSet<String>(localRep.fileHits)
        var indexedVmFiles = 0

        val sbId = ws.daytonaSandboxId
        if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
            daytonaClient.locateCodeInSandbox(
                sandboxId = sbId,
                query = q,
                dir = dir,
                kind = kind,
                isRegex = isRegex,
                includeSnippet = includeSnippet,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).onSuccess { raw ->
                runCatching {
                    val vmObj = JSONObject(raw)
                    indexedVmFiles = vmObj.optInt("indexedFiles", 0)
                    val vmSyms = vmObj.optJSONArray("symbolHits") ?: JSONArray()
                    for (i in 0 until vmSyms.length()) {
                        val s = vmSyms.optJSONObject(i) ?: continue
                        addSym(
                            s.optString("path"),
                            s.optString("name"),
                            s.optString("kind"),
                            s.optString("signature"),
                            s.optInt("startLine"),
                            s.optInt("endLine"),
                        )
                    }
                    val vmLines = vmObj.optJSONArray("lineHits") ?: JSONArray()
                    for (i in 0 until vmLines.length()) {
                        val h = vmLines.optJSONObject(i) ?: continue
                        addLineHit(
                            h.optString("path"),
                            h.optInt("line"),
                            h.optString("enclosingSymbol").ifBlank { null },
                            if (includeSnippet) h.optString("snippet").ifBlank { null } else null,
                        )
                    }
                    val vmFiles = vmObj.optJSONArray("fileHits") ?: JSONArray()
                    for (i in 0 until vmFiles.length()) {
                        vmFiles.optString(i).takeIf { it.isNotBlank() }?.let { fileSeen.add(it) }
                    }
                }
            }
        }

        if (symArr.length() == 0 && lineArr.length() == 0 && githubProject != null) {
            val ghHits = gitHubClient.searchCode(githubProject, q, settings.githubToken)
            for (h in ghHits) {
                val path = h["path"]?.toString().orEmpty()
                val lno = (h["line"] as? Number)?.toInt() ?: 0
                if (path.isNotBlank() && lno > 0) {
                    addLineHit(
                        path = path,
                        line = lno,
                        enclosing = h["enclosingSymbol"]?.toString(),
                        snippet = if (includeSnippet) h["snippet"]?.toString() else null,
                    )
                } else if (path.isNotBlank()) {
                    fileSeen.add(path)
                }
            }
        }

        val totalHits = symArr.length() + lineArr.length() + fileSeen.size
        val out = JSONObject()
            .put("query", q)
            .put("symbolHits", symArr)
            .put("lineHits", lineArr)
            .put("fileHits", JSONArray(fileSeen.take(25)))
            .put("summary", "${symArr.length()} simbol, ${lineArr.length()} baris, ${fileSeen.size} file")
        if (indexedVmFiles > 0) out.put("indexedVmFiles", indexedVmFiles)
        if (totalHits == 0) out.put("note", "Tidak ditemukan kecocokan untuk '$q'.")
        return true to out
    }

    private suspend fun outlineFileUnified(
        rawPath: String,
        query: String,
        ws: VirtualWorkspace,
        attachmentFiles: Map<String, String>,
        githubProject: GitHubProjectContext?,
        settings: AppSettings,
    ): Pair<Boolean, JSONObject> {
        val p = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        val localText = ws.files[p]?.content
            ?: attachmentFiles[rawPath.trim()]
            ?: attachmentFiles[p]
        if (localText != null) {
            val symbols = WorkspaceToolHelpers.extractFileOutline(localText, query)
            val totalLines = localText.count { it == '\n' } + 1
            return true to JSONObject()
                .put("path", p.ifBlank { rawPath })
                .put("totalLines", totalLines)
                .put("symbols", JSONArray(symbols))
                .put("summary", "${symbols.size} simbol ($totalLines baris)")
        }

        val sbId = ws.daytonaSandboxId
        if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
            val vmRes = daytonaClient.outlineFileInSandbox(
                sandboxId = sbId,
                filePath = p,
                query = query,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            vmRes.getOrNull()?.let { rawJson ->
                runCatching {
                    val obj = JSONObject(rawJson)
                    if (obj.optBoolean("ok", false)) {
                        val syms = obj.optJSONArray("symbols") ?: JSONArray()
                        val totalLines = obj.optInt("totalLines", 0)
                        return true to JSONObject()
                            .put("path", p)
                            .put("totalLines", totalLines)
                            .put("symbols", syms)
                            .put("summary", "${syms.length()} simbol VM ($totalLines baris)")
                    }
                }
            }
        }

        val ghText = githubProject?.let {
            gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
        } ?: return false to JSONObject().put("error", "File tidak ditemukan: $rawPath")
        val symbols = WorkspaceToolHelpers.extractFileOutline(ghText, query)
        val totalLines = ghText.count { it == '\n' } + 1
        return true to JSONObject()
            .put("path", p)
            .put("totalLines", totalLines)
            .put("symbols", JSONArray(symbols))
            .put("summary", "${symbols.size} simbol ($totalLines baris)")
    }

    private suspend fun readLinesUnified(
        rawPath: String,
        startLine: Int?,
        endLine: Int?,
        ws: VirtualWorkspace,
        attachmentFiles: Map<String, String>,
        githubProject: GitHubProjectContext?,
        settings: AppSettings,
        maxChars: Int = 28_000,
        maxDefaultLines: Int = 260,
    ): Pair<Boolean, JSONObject> {
        val p = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        val localText = ws.files[p]?.content
            ?: attachmentFiles[rawPath.trim()]
            ?: attachmentFiles[p]
        if (localText != null) {
            val slice = WorkspaceToolHelpers.formatLineNumberedSlice(
                content = localText,
                startLine = startLine,
                endLine = endLine,
                maxChars = maxChars,
                maxDefaultLines = maxDefaultLines,
            )
            val out = JSONObject()
                .put("path", p.ifBlank { rawPath })
                .put("startLine", slice.startLine)
                .put("endLine", slice.endLine)
                .put("totalLines", slice.totalLines)
                .put("truncated", slice.truncated)
                .put("content", slice.content)
                .put("summary", "${p.ifBlank { rawPath }} (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
            if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
            return true to out
        }

        val sbId = ws.daytonaSandboxId
        if (!sbId.isNullOrBlank() && settings.daytonaApiKey.isNotBlank()) {
            val hasExplicitRange = startLine != null || endLine != null
            val reqStart = startLine?.coerceAtLeast(1) ?: 1
            val reqEnd = endLine ?: if (!hasExplicitRange) maxDefaultLines else null
            val vmRead = daytonaClient.readFile(
                sandboxId = sbId,
                filePath = p,
                startLine = reqStart,
                endLine = reqEnd,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            vmRead.getOrNull()?.let { (rawSlice, totalLines) ->
                val rawLines = rawSlice.trimEnd('\n').let { if (it.isEmpty()) emptyList() else it.split('\n') }
                val width = maxOf(3, totalLines.toString().length)
                val sb = StringBuilder()
                var actualEnd = reqStart - 1
                var truncated = !hasExplicitRange && totalLines > maxDefaultLines
                for ((idx, ln) in rawLines.withIndex()) {
                    val lineNo = reqStart + idx
                    val formatted = "${lineNo.toString().padStart(width, ' ')}| $ln"
                    if (sb.length + formatted.length + 1 > maxChars && sb.isNotEmpty()) {
                        truncated = true
                        break
                    }
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(formatted)
                    actualEnd = lineNo
                }
                val out = JSONObject()
                    .put("path", p)
                    .put("startLine", if (totalLines == 0) 0 else reqStart)
                    .put("endLine", maxOf(actualEnd, if (totalLines == 0) 0 else reqStart))
                    .put("totalLines", totalLines)
                    .put("truncated", truncated)
                    .put("content", sb.toString())
                    .put("summary", "$p (L$reqStart-L${maxOf(actualEnd, reqStart)}/$totalLines)")
                if ((truncated || totalLines > maxDefaultLines) && !hasExplicitRange) {
                    daytonaClient.outlineFileInSandbox(
                        sandboxId = sbId,
                        filePath = p,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).onSuccess { outlineRaw ->
                        runCatching {
                            val syms = JSONObject(outlineRaw).optJSONArray("symbols")
                            if (syms != null && syms.length() > 0) {
                                val limited = JSONArray()
                                for (i in 0 until minOf(syms.length(), 90)) limited.put(syms.getString(i))
                                out.put("outlineMap", limited)
                            }
                        }
                    }
                }
                return true to out
            }
        }

        val ghText = githubProject?.let {
            gitHubClient.fetchRawFile(it.owner, it.repo, it.branch, p, settings.githubToken)
        } ?: return false to JSONObject().put("error", "File tidak ditemukan: $rawPath")
        val slice = WorkspaceToolHelpers.formatLineNumberedSlice(
            content = ghText,
            startLine = startLine,
            endLine = endLine,
            maxChars = maxChars,
            maxDefaultLines = maxDefaultLines,
        )
        val out = JSONObject()
            .put("path", p)
            .put("startLine", slice.startLine)
            .put("endLine", slice.endLine)
            .put("totalLines", slice.totalLines)
            .put("truncated", slice.truncated)
            .put("content", slice.content)
            .put("summary", "$p (L${slice.startLine}-L${slice.endLine}/${slice.totalLines})")
        if (slice.outlineMap.isNotEmpty()) out.put("outlineMap", JSONArray(slice.outlineMap))
        return true to out
    }

    private fun summarizeToolArgs(name: String, a: JSONObject): String = when {
        name.startsWith("sandbox_") -> a.optString("command").ifBlank { if (name == "sandbox_start_preview") "port ${a.optInt("port", 5173)}" else name }
        name == "workspace_init_project" -> a.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
        name == "code_locate" || name == "workspace_search" -> {
            val q = a.optString("query").ifBlank { a.optString("pattern") }
            "\"${q.take(45)}\""
        }
        name == "code_outline" || name == "workspace_file_outline" ->
            WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
        name == "code_read_lines" || name == "workspace_read_file" || name == "github_read_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
            if (a.has("startLine") || a.has("endLine")) {
                val s = if (a.has("startLine")) a.optInt("startLine") else 1
                val e = if (a.has("endLine")) a.optInt("endLine").toString() else "end"
                "$p:$s-$e"
            } else {
                p
            }
        }
        name == "workspace_write_file" || name == "workspace_patch_file" || name == "workspace_delete_file" ->
            WorkspaceEngine.normalizeWorkspacePath(a.optString("path")).ifBlank { name }
        name == "emergent_update_task" -> "${a.optString("taskId")}:${a.optString("status")}"
        else -> a.optString("path").ifBlank { a.optString("title") }.ifBlank { name }
    }

    private fun buildCodeIntelDeclarations(): List<JSONObject> = listOf(
        toolDecl(
            "code_locate",
            "Cari lokasi simbol (nama class/fungsi/hook dengan Lstart-Lend), baris kode (+ enclosing symbol & snippet), atau nama file secara cepat di repo GitHub, VM Daytona, workspace, dan lampiran besar.",
            """{"type":"OBJECT","properties":{"query":{"type":"STRING","description":"Nama fungsi/class/variabel, potongan kode, regex, atau fragmen path file."},"dir":{"type":"STRING","description":"Opsional: filter subfolder seperti src/components"},"kind":{"type":"STRING","enum":["all","symbol","text","file"],"description":"Default 'all'. Gunakan 'symbol' untuk lompat langsung ke definisi fungsi/class."},"isRegex":{"type":"BOOLEAN"},"includeSnippet":{"type":"BOOLEAN"}},"required":["query"]}""",
        ),
        toolDecl(
            "code_outline",
            "Ekstrak peta simbol (class, interface, fun/function, @Composable, hook, heading) beserta rentang baris Lstart-Lend dari file besar tanpa membaca seluruh isi file.",
            """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"query":{"type":"STRING","description":"Opsional: filter nama simbol"}},"required":["path"]}""",
        ),
        toolDecl(
            "code_read_lines",
            "Baca baris tertentu dengan nomor baris (NNN| ) dari file workspace, GitHub, Daytona VM, atau lampiran besar. Selalu gunakan startLine/endLine untuk file ribuan baris.",
            """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}""",
        ),
    )

    private fun buildWorkspaceDeclarations(): List<JSONObject> = listOf(
        toolDecl("emergent_ask_clarification", "Tampilkan kartu pertanyaan interaktif + rekomendasi AI.", """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"subtitle":{"type":"STRING"},"recommendation":{"type":"STRING"},"questions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"question":{"type":"STRING"},"type":{"type":"STRING"},"placeholder":{"type":"STRING"},"allowCustomInput":{"type":"BOOLEAN"},"options":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"label":{"type":"STRING"},"description":{"type":"STRING"},"recommended":{"type":"BOOLEAN"}},"required":["id","label"]}}},"required":["id","question","type"]}}},"required":["title","questions"]}"""),
        toolDecl("emergent_set_plan", "Tetapkan Blueprint Plan & daftar task di Emergent Plan Card (gunakan mode='merge' saat menambah task lanjutan tanpa mereset tahap yang sudah selesai).", """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"summary":{"type":"STRING"},"mode":{"type":"STRING","enum":["merge","replace"]},"stack":{"type":"ARRAY","items":{"type":"STRING"}},"status":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"tasks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"title":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"detail":{"type":"STRING"}},"required":["id","title","status"]}}},"required":["title","summary","tasks"]}"""),
        toolDecl("emergent_update_task", "Update status satu task di Emergent Plan Card.", """{"type":"OBJECT","properties":{"taskId":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"planStatus":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"detail":{"type":"STRING"}},"required":["taskId","status"]}"""),
        toolDecl("workspace_init_project", "Scaffold proyek baru sekaligus dalam 1 langkah (via CLI resmi di Daytona atau template instan). Gunakan ini daripada menulis package.json/vite.config/tsconfig satu per satu.", """{"type":"OBJECT","properties":{"template":{"type":"STRING","enum":["vite-react-ts","vite-vanilla-ts","nextjs-app","node-express-api","static-html"]},"projectTitle":{"type":"STRING"},"extraDependencies":{"type":"ARRAY","items":{"type":"STRING"}},"installDeps":{"type":"BOOLEAN"},"overwrite":{"type":"BOOLEAN"}},"required":["template"]}"""),
        toolDecl("workspace_list_files", "Daftar file di Emergent Virtual Workspace.", """{"type":"OBJECT","properties":{"dir":{"type":"STRING"},"query":{"type":"STRING"}}}"""),
        toolDecl("workspace_file_outline", "Ekstrak daftar simbol & rentang nomor baris (Lstart-Lend) dari file (termasuk file VM & GitHub).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"query":{"type":"STRING"}},"required":["path"]}"""),
        toolDecl("workspace_read_file", "Membaca file dengan nomor baris (mendukung startLine/endLine & otomatis menyertakan outlineMap bila file besar).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
        toolDecl("workspace_read_files", "Membaca hingga 6 file sekaligus (mendukung rentang startLine/endLine per file).", """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}}},"required":["files"]}"""),
        toolDecl("workspace_write_file", "Menulis atau membuat file fitur/komponen lengkap tanpa placeholder (jangan dipakai untuk config boilerplate awal jika workspace_init_project belum dipanggil).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING"}},"required":["path","content"]}"""),
        toolDecl("workspace_patch_file", "Mengedit blok tertentu pada file yang sudah ada.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["path","replace"]}"""),
        toolDecl("workspace_delete_file", "Menghapus file dari workspace.", """{"type":"OBJECT","properties":{"path":{"type":"STRING"}},"required":["path"]}"""),
        toolDecl("workspace_verify_project", "Memvalidasi entry point dan kebersihan proyek workspace.", """{"type":"OBJECT","properties":{}}"""),
        toolDecl("workspace_search", "Mencari simbol, teks/regex + enclosing symbol & snippet di workspace dan Daytona VM.", """{"type":"OBJECT","properties":{"pattern":{"type":"STRING"},"dir":{"type":"STRING"},"isRegex":{"type":"BOOLEAN"}},"required":["pattern"]}"""),
    )

    private fun buildGitHubDeclarations(): List<JSONObject> = listOf(
        toolDecl("github_list_files", "Daftar file di GitHub repo terhubung.", """{"type":"OBJECT","properties":{"prefix":{"type":"STRING"}}}"""),
        toolDecl("github_read_file", "Membaca isi file bernomor baris dari GitHub repo (otomatis outlineMap bila besar).", """{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"}},"required":["path"]}"""),
        toolDecl("github_search_code", "Mencari kode di GitHub repo terhubung dengan nomor baris & enclosing symbol.", """{"type":"OBJECT","properties":{"query":{"type":"STRING"}},"required":["query"]}"""),
    )

    private fun buildDaytonaDeclarations(): List<JSONObject> = listOf(
        toolDecl("sandbox_clone_github", "Clone repository GitHub ke Daytona VM + otomatis membangun indeks simbol & baris.", """{"type":"OBJECT","properties":{"owner":{"type":"STRING"},"repo":{"type":"STRING"},"branch":{"type":"STRING"}}}"""),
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
