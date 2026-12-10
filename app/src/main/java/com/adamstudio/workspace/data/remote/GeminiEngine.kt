package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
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
    internal val keyPoolManager: KeyPoolCooldownManager,
    internal val gitHubClient: GitHubClient,
    internal val daytonaClient: DaytonaClient,
) {
    internal val streamClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    internal val quickClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    internal val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    fun cancelActiveRequests() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
    }

    internal val mediaJson = "application/json; charset=utf-8".toMediaType()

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
                geminiBaseUrl = settings.geminiBaseUrl,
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
                coroutineContext.ensureActive()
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
                coroutineContext.ensureActive()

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

    // =========================================================================
    // Supporting Single-Shot Gemini Helpers
    // =========================================================================

    suspend fun countAttachmentTokensExact(
        model: String,
        attachment: Attachment,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Int? = countAttachmentTokensExactImpl(model, attachment, rawApiKeys, geminiBaseUrl)

    suspend fun generateSingleTurnText(
        prompt: String,
        preferredModel: String,
        rawApiKeys: String,
        maxTokens: Int = 2048,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = generateSingleTurnTextImpl(prompt, preferredModel, rawApiKeys, maxTokens, geminiBaseUrl)

    suspend fun enhancePrompt(
        draft: String,
        rawApiKeys: String,
        model: String,
        demoMode: Boolean = false,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = enhancePromptImpl(draft, rawApiKeys, model, demoMode, geminiBaseUrl)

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
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = generateCommitMessageImpl(
        owner, repo, branch, addedPaths, modifiedPaths, deletedPaths, detailMode, rawApiKeys, model, geminiBaseUrl
    )

    suspend fun transcribeWavAudio(
        wavBytes: ByteArray,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = transcribeWavAudioImpl(wavBytes, rawApiKeys, model, geminiBaseUrl)

    suspend fun compactContextIncremental(
        messagesToCompact: List<ChatMessage>,
        existingSummary: String?,
        model: String,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        onProgress: (String) -> Unit,
    ): Result<String> = compactContextIncrementalImpl(messagesToCompact, existingSummary, model, rawApiKeys, geminiBaseUrl, onProgress)
}
