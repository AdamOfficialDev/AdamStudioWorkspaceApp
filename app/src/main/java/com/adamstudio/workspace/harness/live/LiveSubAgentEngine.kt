package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.JarvisRoutineStep
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.harness.web.GeminiWebResearchTools
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlService
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Execution engine for J.A.R.V.I.S.'s 5 specialized Live sub-agents:
 * 1. UI Navigator (`delegate_ui_mission`)
 * 2. Research Intel (`delegate_web_research`)
 * 3. Workspace Architect (`delegate_workspace_task`)
 * 4. Personal Memory (`jarvis_memory`)
 * 5. Routine Automation (`jarvis_routine`)
 */
internal object LiveSubAgentEngine {

    private val UI_NAVIGATOR_ALLOWED_TOOLS = setOf(
        "observe_screen",
        "extract_screen_digest",
        "tap_node",
        "tap_element",
        "tap_screen",
        "long_press",
        "double_tap",
        "swipe_scroll",
        "drag_swipe",
        "type_text",
        "press_key",
        "global_action",
        "scroll_until_found",
        "wait_and_tap",
        "search_in_app",
        "open_app",
        "wait_ms",
    )

    suspend fun runUiNavigatorMission(
        goalRaw: String,
        maxStepsRaw: Int,
        startAppRaw: String,
        runtime: LiveHarnessRuntime,
        openAppHandler: (String) -> LiveActionExecutionResult,
        executeStepFn: suspend (toolName: String, argsJson: String) -> LiveActionExecutionResult,
    ): LiveActionExecutionResult {
        val goal = goalRaw.trim()
        if (goal.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Misi UI kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter goal wajib diisi."),
            )
        }
        val svc = runtime.accessibilityProvider()
            ?: return LiveActionExecutionResult(
                summaryLabel = "Butuh izin Aksesibilitas",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", "ACCESSIBILITY")
                    .put("error", "Sub-agent UI Navigator membutuhkan Layanan Aksesibilitas aktif."),
            )

        val maxSteps = maxStepsRaw.coerceIn(1, 12)
        val history = JSONArray()
        val failedActionsInPkg = LinkedHashSet<String>()
        var lastPkg = ""

        val cleanStartApp = startAppRaw.trim()
        if (cleanStartApp.isNotEmpty()) {
            val openRes = openAppHandler(cleanStartApp)
            history.put(
                JSONObject()
                    .put("step", 0)
                    .put("tool", "open_app")
                    .put("ok", openRes.responseJson.optBoolean("ok", false))
                    .put("summary", openRes.summaryLabel),
            )
            if (openRes.responseJson.optBoolean("ok", false)) {
                runtime.settleDelayFn(700L)
                runtime.requestImmediateFrame()
            }
        }

        var completed = false
        var finalSummary = ""
        var abortedBySensitive = false
        var stepsExecuted = 0

        for (step in 1..maxSteps) {
            val dump = runCatching { svc.dumpScreenElements(65) }
                .getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "dump gagal") }
            val digest = runCatching { svc.extractScreenDigest(32) }
                .getOrElse { JSONObject().put("ok", false) }
            val fgPkg = dump.optString("package")
                .ifBlank { runtime.foregroundPackageProvider?.invoke().orEmpty() }

            if (fgPkg != lastPkg) {
                failedActionsInPkg.clear()
                lastPkg = fgPkg
            }

            if (LivePrivacyGuard.isSensitivePackage(fgPkg)) {
                abortedBySensitive = true
                finalSummary = "Misi UI dihentikan otomatis karena memasuki aplikasi sensitif ($fgPkg)."
                break
            }

            val planRaw = requestUiNavigatorPlan(
                goal = goal,
                step = step,
                maxSteps = maxSteps,
                screenDump = dump,
                screenDigest = digest,
                history = history,
                failedSignatures = failedActionsInPkg,
                runtime = runtime,
            )

            val planObj = parseJsonObjectFromLlm(planRaw.getOrNull())
            if (planRaw.isFailure || planObj == null) {
                val errMsg = planRaw.exceptionOrNull()?.message ?: "UI Navigator gagal merencanakan langkah ke-$step."
                return LiveActionExecutionResult(
                    summaryLabel = "UI Navigator gagal",
                    responseJson = JSONObject()
                        .put("ok", false)
                        .put("goal", goal)
                        .put("stepsExecuted", stepsExecuted)
                        .put("history", history)
                        .put("error", errMsg),
                )
            }

            val isDone = planObj.optBoolean("done", false)
            finalSummary = planObj.optString("summary").trim()
            if (isDone) {
                completed = true
                break
            }

            val plannedTool = LiveToolRegistry.resolve(planObj.optString("tool"))?.name ?: planObj.optString("tool").trim()
            if (plannedTool !in UI_NAVIGATOR_ALLOWED_TOOLS) {
                finalSummary = "Perencana UI memilih tool tidak diizinkan ($plannedTool)."
                break
            }
            val plannedArgs = planObj.optJSONObject("args") ?: JSONObject()
            val actionSignature = "$fgPkg|$plannedTool|${plannedArgs.toString().take(120)}"
            if (actionSignature in failedActionsInPkg && plannedTool !in setOf("observe_screen", "swipe_scroll", "wait_ms")) {
                finalSummary = "Menghindari pengulangan aksi gagal yang sama ($plannedTool)."
                break
            }

            val stepRes = try {
                executeStepFn(plannedTool, plannedArgs.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LiveActionExecutionResult(
                    summaryLabel = "Gagal $plannedTool",
                    responseJson = JSONObject().put("ok", false).put("error", e.message ?: "error"),
                )
            }

            stepsExecuted += 1
            val stepOk = stepRes.responseJson.optBoolean("ok", false)
            if (!stepOk) {
                failedActionsInPkg.add(actionSignature)
            }
            history.put(
                JSONObject()
                    .put("step", step)
                    .put("package", fgPkg)
                    .put("tool", plannedTool)
                    .put("ok", stepOk)
                    .put("summary", stepRes.summaryLabel)
                    .apply {
                        val err = stepRes.responseJson.optString("error")
                        if (!stepOk && err.isNotBlank()) put("error", err.take(180))
                    },
            )
            runtime.settleDelayFn(240L)
            runtime.requestImmediateFrame()
        }

        val finalSnap = runCatching { svc.dumpScreenElements(40) }.getOrNull()
        val ok = completed || (!abortedBySensitive && stepsExecuted > 0)
        val summary = finalSummary.ifBlank {
            when {
                abortedBySensitive -> "Misi UI dihentikan demi privasi ($lastPkg)."
                completed -> "Misi UI selesai dalam $stepsExecuted langkah."
                else -> "Misi UI menjalankan $stepsExecuted/$maxSteps langkah."
            }
        }
        return LiveActionExecutionResult(
            summaryLabel = if (completed) "UI Mission selesai" else "UI Mission ($stepsExecuted langkah)",
            responseJson = JSONObject()
                .put("ok", ok)
                .put("completed", completed)
                .put("abortedBySensitiveScreen", abortedBySensitive)
                .put("goal", goal)
                .put("stepsExecuted", stepsExecuted)
                .put("summary", summary)
                .put("history", history)
                .apply {
                    if (finalSnap != null && finalSnap.optBoolean("ok", false)) {
                        put("screenAfter", LiveHarnessOrchestrator.compactSnapshot(finalSnap))
                    }
                },
        )
    }

    private suspend fun requestUiNavigatorPlan(
        goal: String,
        step: Int,
        maxSteps: Int,
        screenDump: JSONObject,
        screenDigest: JSONObject,
        history: JSONArray,
        failedSignatures: Set<String>,
        runtime: LiveHarnessRuntime,
    ): Result<String> {
        val compactScreen = if (screenDump.optBoolean("ok", false)) {
            LiveHarnessOrchestrator.compactSnapshot(screenDump).toString().take(9_000)
        } else {
            screenDump.toString()
        }
        val digestText = screenDigest.optString("digestText").take(2_500)
        val prompt = buildString {
            appendLine("You are J.A.R.V.I.S. UI Navigator Sub-Agent controlling an Android phone step-by-step.")
            appendLine("GOAL: $goal")
            appendLine("STEP: $step / $maxSteps")
            appendLine("ALLOWED TOOLS: tap_node(index), tap_element(text), tap_screen(x,y), long_press, double_tap, swipe_scroll(direction,amount), type_text(text,target_index,clear_existing,press_enter), press_key(key), global_action(action), scroll_until_found(query,direction,max_scrolls,tap_if_found), wait_and_tap(query,timeout_ms), search_in_app(app_name,query), open_app(app_name), wait_ms(ms).")
            appendLine("PREVIOUS STEPS: $history")
            if (failedSignatures.isNotEmpty()) {
                appendLine("AVOID REPEATING FAILED ACTIONS: ${failedSignatures.joinToString("; ")}")
            }
            if (digestText.isNotBlank()) {
                appendLine("SCREEN TEXT DIGEST:\n$digestText")
            }
            appendLine("SCREEN ELEMENTS (real_display_0_1000):\n$compactScreen")
            appendLine()
            appendLine("Respond ONLY with strict JSON object:")
            appendLine("""{"done": boolean, "summary": "short status for Adam", "tool": "tool_name_if_not_done", "args": { ... }}""")
        }

        runtime.uiPlanner?.let { planner ->
            return planner(prompt)
        }

        val harnessRuntime = runtime.harnessRuntimeProvider?.invoke()
            ?: return Result.failure(IllegalStateException("Runtime AI belum tersedia untuk UI Navigator."))
        val settings = runtime.settingsProvider?.invoke() ?: AppSettings()
        val fastModel = ModelCatalog.resolveTieredModel(
            primaryModel = ModelCatalog.DEFAULT_MODEL_ID,
            task = ModelCatalog.HarnessModelTask.CONTEXT_COMPACTION,
            geminiBaseUrl = settings.geminiBaseUrl,
            enableTieredRouting = settings.enableTieredModelRouting,
            fastModelOverride = settings.tieredFastModel,
            reviewModelOverride = settings.tieredWorkerModel,
            fallbackModel = settings.fallbackModel,
        )
        return SingleTurnAiService.generateSingleTurnText(
            runtime = harnessRuntime,
            prompt = prompt,
            preferredModel = fastModel,
            rawApiKeys = settings.apiKey,
            maxTokens = 768,
            geminiBaseUrl = settings.geminiBaseUrl,
        )
    }

    suspend fun runResearchIntel(
        actionRaw: String,
        queryOrUrlRaw: String,
        maxChars: Int,
        offsetChars: Int,
        runtime: LiveHarnessRuntime,
    ): LiveActionExecutionResult {
        val target = queryOrUrlRaw.trim()
        if (target.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Riset web kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter query_or_url wajib diisi."),
            )
        }
        val cleanAction = when (actionRaw.trim().lowercase()) {
            "fetch", "read", "url", "open_read" -> "fetch"
            "search", "web", "google" -> "search"
            else -> if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
                "fetch"
            } else {
                "search"
            }
        }

        val customExecutor = runtime.webResearchExecutor
        val toolResult: AgentToolResult = if (customExecutor != null) {
            customExecutor(cleanAction, target, maxChars, offsetChars)
        } else {
            val harnessRuntime = runtime.harnessRuntimeProvider?.invoke()
                ?: return LiveActionExecutionResult(
                    summaryLabel = "Runtime riset belum siap",
                    responseJson = JSONObject().put("ok", false).put("error", "HarnessRuntime belum tersedia untuk riset web."),
                )
            val settings = runtime.settingsProvider?.invoke() ?: AppSettings()
            if (cleanAction == "fetch") {
                GeminiWebResearchTools.fetchUrlCleanText(
                    rawUrl = target,
                    maxChars = maxChars.coerceIn(500, 12_000),
                    offsetChars = offsetChars.coerceAtLeast(0),
                    httpClient = harnessRuntime.quickClient,
                    activeCalls = harnessRuntime.activeCalls,
                )
            } else {
                val searchModel = ModelCatalog.resolveTieredModel(
                    primaryModel = ModelCatalog.DEFAULT_MODEL_ID,
                    task = ModelCatalog.HarnessModelTask.SUBAGENT_EXPLORATION,
                    geminiBaseUrl = settings.geminiBaseUrl,
                    enableTieredRouting = settings.enableTieredModelRouting,
                    fastModelOverride = settings.tieredFastModel,
                    reviewModelOverride = settings.tieredWorkerModel,
                    fallbackModel = settings.fallbackModel,
                )
                GeminiWebResearchTools.searchDocsWithGrounding(
                    query = target,
                    preferredModel = searchModel,
                    settings = settings,
                    keyPoolManager = harnessRuntime.keyPoolManager,
                    httpClient = harnessRuntime.quickClient,
                    activeCalls = harnessRuntime.activeCalls,
                )
            }
        }

        val payload = toolResult.json
        val ok = payload.optBoolean("ok", toolResult.ok)
        if (!ok) {
            return LiveActionExecutionResult(
                summaryLabel = if (cleanAction == "fetch") "Gagal membaca URL" else "Pencarian web gagal",
                responseJson = payload,
            )
        }

        val spokenDigest = if (cleanAction == "fetch") {
            val title = payload.optString("title").orEmpty().trim()
            val content = payload.optString("content").orEmpty().trim()
            val prefix = if (title.isNotEmpty()) "$title: " else ""
            (prefix + content).take(1_400)
        } else {
            payload.optString("answer").orEmpty().trim().take(1_600)
        }
        payload.put("action", cleanAction)
        payload.put("spokenDigest", spokenDigest)

        val summary = if (cleanAction == "fetch") {
            "Baca web: ${payload.optString("title").orEmpty().ifBlank { target }.take(28)}"
        } else {
            val sourceCount = payload.optJSONArray("sources")?.length() ?: 0
            "Riset: ${target.take(22)} ($sourceCount sumber)"
        }
        return LiveActionExecutionResult(
            summaryLabel = summary,
            responseJson = payload,
        )
    }

    suspend fun runWorkspaceArchitect(
        args: JSONObject,
        runtime: LiveHarnessRuntime,
    ): LiveActionExecutionResult {
        val snapshot = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snapshot != null && !snapshot.workspaceBridgeEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Jembatan Workspace nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveWorkspaceBridgeEnabled")
                    .put("error", "Jembatan Workspace Adam Studio dimatikan di Pengaturan Live."),
            )
        }
        val delegate = runtime.workspaceDelegateProvider?.invoke() ?: runtime.workspaceDelegate
            ?: return LiveActionExecutionResult(
                summaryLabel = "Workspace bridge belum terpasang",
                responseJson = JSONObject().put("ok", false).put("error", "LiveWorkspaceDelegate belum terhubung."),
            )

        val action = args.optString("action").trim().lowercase().ifBlank { "status" }
        val projectQuery = args.optString("project_query").trim()
        val resJson = when (action) {
            "status" -> delegate.getWorkspaceStatusJson()
            "list_projects", "list" -> delegate.listProjectsJson(
                query = args.optString("query").ifBlank { projectQuery },
                limit = args.optInt("limit", 12),
            )
            "open_project", "open" -> delegate.openProject(projectQuery)
            "inspect_files", "files" -> delegate.inspectProjectFilesJson(
                projectQuery = projectQuery,
                prefix = args.optString("prefix"),
            )
            "read_file", "read" -> delegate.readProjectFileJson(
                projectQuery = projectQuery,
                filePath = args.optString("file_path"),
                startLine = if (args.has("start_line") && !args.isNull("start_line")) args.optInt("start_line") else null,
                endLine = if (args.has("end_line") && !args.isNull("end_line")) args.optInt("end_line") else null,
            )
            "search_code", "search" -> delegate.searchProjectCodeJson(
                projectQuery = projectQuery,
                searchQuery = args.optString("query"),
            )
            "create_project", "create" -> delegate.createProject(
                title = args.optString("title"),
                builderModeRaw = args.optString("builder_mode", "EMERGENT"),
                initialPrompt = args.optString("prompt"),
                autoStart = args.optBoolean("auto_start", false),
            )
            "send_task", "run_task", "steer" -> delegate.sendTaskToProject(
                projectQuery = projectQuery,
                prompt = args.optString("prompt"),
                openSheet = args.optBoolean("open_sheet", false),
            )
            "create_checkpoint", "checkpoint" -> delegate.createCheckpoint(
                projectQuery = projectQuery,
                label = args.optString("label"),
            )
            "list_checkpoints", "checkpoints" -> delegate.listCheckpointsJson(projectQuery)
            else -> JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Action workspace tidak dikenal ('$action'). Gunakan: status, list_projects, open_project, inspect_files, read_file, search_code, create_project, send_task, create_checkpoint, atau list_checkpoints.",
                )
        }

        val ok = resJson.optBoolean("ok", false)
        val label = when {
            !ok -> "Workspace $action gagal"
            action == "create_project" -> "Buat proyek: ${resJson.optString("title").take(22)}"
            action == "send_task" -> "Kirim tugas ke Studio"
            action == "open_project" -> "Buka proyek: ${resJson.optString("title").take(22)}"
            action == "create_checkpoint" -> "Simpan checkpoint"
            else -> "Workspace: $action"
        }
        return LiveActionExecutionResult(summaryLabel = label, responseJson = resJson)
    }

    suspend fun runPersonalMemoryAction(
        args: JSONObject,
        runtime: LiveHarnessRuntime,
    ): LiveActionExecutionResult {
        val snapshot = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snapshot != null && !snapshot.memoryEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Memori J.A.R.V.I.S. nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveMemoryEnabled")
                    .put("error", "Fitur Memori Jangka Panjang J.A.R.V.I.S. dimatikan di Pengaturan Live."),
            )
        }
        val store: JarvisMemoryStore = runtime.memoryStore
            ?: return LiveActionExecutionResult(
                summaryLabel = "Store memori belum siap",
                responseJson = JSONObject().put("ok", false).put("error", "JarvisMemoryStore belum terpasang."),
            )

        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "save", "remember", "set" -> {
                val key = args.optString("key").trim()
                val value = args.optString("value").trim()
                if (key.isEmpty() || value.isEmpty()) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Memori belum lengkap",
                        responseJson = JSONObject().put("ok", false).put("error", "Parameter key dan value wajib diisi."),
                    )
                }
                val category = args.optString("category", "general")
                val entry = store.saveMemory(key, value, category)
                runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = "Ingat: ${entry.key.take(24)}",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("id", entry.id)
                        .put("key", entry.key)
                        .put("value", entry.value)
                        .put("category", entry.category),
                )
            }
            "recall", "search", "get", "list" -> {
                val entries = store.recallMemories(
                    query = args.optString("query").ifBlank { args.optString("key") },
                    category = args.optString("category"),
                )
                val arr = JSONArray()
                entries.forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("id", m.id)
                            .put("key", m.key)
                            .put("value", m.value)
                            .put("category", m.category)
                            .put("updatedAt", m.updatedAt),
                    )
                }
                LiveActionExecutionResult(
                    summaryLabel = "${entries.size} memori ditemukan",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("count", entries.size)
                        .put("memories", arr),
                )
            }
            "forget", "delete", "remove" -> {
                val target = args.optString("key").ifBlank { args.optString("id") }.trim()
                val removed = store.forgetMemory(target)
                if (removed) runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = if (removed) "Hapus memori: ${target.take(22)}" else "Memori tidak ditemukan",
                    responseJson = JSONObject()
                        .put("ok", removed)
                        .put("target", target)
                        .apply { if (!removed) put("error", "Memori '$target' tidak ditemukan.") },
                )
            }
            "clear_all" -> {
                store.clearAll()
                runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = "Semua memori dibersihkan",
                    responseJson = JSONObject().put("ok", true),
                )
            }
            else -> LiveActionExecutionResult(
                summaryLabel = "Aksi memori tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan action: save, recall, forget, atau clear_all."),
            )
        }
    }

    suspend fun runJarvisRoutineAction(
        args: JSONObject,
        runtime: LiveHarnessRuntime,
        executeStepFn: suspend (toolName: String, argsJson: String) -> LiveActionExecutionResult,
    ): LiveActionExecutionResult {
        val snapshot = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snapshot != null && !snapshot.memoryEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Rutinitas J.A.R.V.I.S. nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveMemoryEnabled")
                    .put("error", "Fitur Memori & Rutinitas J.A.R.V.I.S. dimatikan di Pengaturan Live."),
            )
        }
        val store: JarvisMemoryStore = runtime.memoryStore
            ?: return LiveActionExecutionResult(
                summaryLabel = "Store rutinitas belum siap",
                responseJson = JSONObject().put("ok", false).put("error", "JarvisMemoryStore belum terpasang."),
            )

        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "save" -> {
                val name = args.optString("name").trim()
                if (name.isEmpty()) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Nama rutinitas kosong",
                        responseJson = JSONObject().put("ok", false).put("error", "Parameter name wajib diisi."),
                    )
                }
                val parsedSteps = parseRoutineSteps(args.optString("steps_json"))
                if (parsedSteps.isEmpty()) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Langkah rutinitas kosong",
                        responseJson = JSONObject().put("ok", false).put("error", "steps_json wajib berisi array langkah valid [{\"tool\":..., \"args\":{...}}]."),
                    )
                }
                val saved = store.saveRoutine(
                    name = name,
                    description = args.optString("description"),
                    steps = parsedSteps,
                )
                runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = "Simpan rutinitas: ${saved.name.take(20)}",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("id", saved.id)
                        .put("name", saved.name)
                        .put("stepCount", saved.steps.size),
                )
            }
            "list" -> {
                val routines = store.getSnapshot().routines
                val arr = JSONArray()
                routines.forEach { r ->
                    arr.put(
                        JSONObject()
                            .put("id", r.id)
                            .put("name", r.name)
                            .put("description", r.description)
                            .put("stepCount", r.steps.size),
                    )
                }
                LiveActionExecutionResult(
                    summaryLabel = "${routines.size} rutinitas tersimpan",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("count", routines.size)
                        .put("routines", arr),
                )
            }
            "delete", "remove" -> {
                val target = args.optString("name").ifBlank { args.optString("id") }.trim()
                val removed = store.deleteRoutine(target)
                if (removed) runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = if (removed) "Hapus rutinitas" else "Rutinitas tidak ditemukan",
                    responseJson = JSONObject()
                        .put("ok", removed)
                        .put("target", target)
                        .apply { if (!removed) put("error", "Rutinitas '$target' tidak ditemukan.") },
                )
            }
            "run", "execute" -> {
                if (runtime.isInsideRoutineExecution) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Cegah rekursi rutinitas",
                        responseJson = JSONObject().put("ok", false).put("error", "Rutinitas tidak dapat memanggil jarvis_routine secara rekursif."),
                    )
                }
                val target = args.optString("name").ifBlank { args.optString("id") }.trim()
                val routine = store.findRoutine(target)
                    ?: return LiveActionExecutionResult(
                        summaryLabel = "Rutinitas tidak ditemukan",
                        responseJson = JSONObject().put("ok", false).put("error", "Rutinitas '$target' belum tersimpan."),
                    )
                val confirmSensitive = snapshot?.confirmSensitiveActions ?: true
                val resultsArr = JSONArray()
                var completedCount = 0
                var failedReason: String? = null
                for ((idx, step) in routine.steps.take(12).withIndex()) {
                    val canonical = LiveToolRegistry.resolve(step.tool)?.name ?: step.tool.trim()
                    if (canonical == "jarvis_routine") {
                        failedReason = "Langkah #$idx memakai jarvis_routine rekursif (diblokir)."
                        break
                    }
                    val stepArgsObj = runCatching {
                        if (step.argsJson.isBlank()) JSONObject() else JSONObject(step.argsJson)
                    }.getOrDefault(JSONObject())
                    val fgPkg = runtime.foregroundPackageProvider?.invoke().orEmpty()
                    if (LivePrivacyGuard.requiresUserApproval(canonical, stepArgsObj, fgPkg, confirmSensitive)) {
                        failedReason = "Langkah #${idx + 1} ($canonical) memerlukan konfirmasi privasi interaktif dan tidak dijalankan otomatis di dalam rutinitas."
                        break
                    }
                    val res = executeStepFn(canonical, stepArgsObj.toString())
                    val stepOk = res.responseJson.optBoolean("ok", false)
                    resultsArr.put(
                        JSONObject()
                            .put("step", idx + 1)
                            .put("tool", canonical)
                            .put("ok", stepOk)
                            .put("summary", res.summaryLabel),
                    )
                    if (!stepOk) {
                        failedReason = res.responseJson.optString("error").ifBlank { res.summaryLabel }
                        break
                    }
                    completedCount += 1
                    runtime.settleDelayFn(220L)
                }
                val allOk = failedReason == null
                LiveActionExecutionResult(
                    summaryLabel = if (allOk) "Rutinitas ${routine.name} selesai" else "Rutinitas berhenti di langkah ${completedCount + 1}",
                    responseJson = JSONObject()
                        .put("ok", allOk)
                        .put("routineName", routine.name)
                        .put("stepsCompleted", completedCount)
                        .put("totalSteps", routine.steps.size)
                        .put("results", resultsArr)
                        .apply { if (failedReason != null) put("error", failedReason) },
                )
            }
            else -> LiveActionExecutionResult(
                summaryLabel = "Aksi rutinitas tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan action: save, list, run, atau delete."),
            )
        }
    }

    internal fun parseRoutineSteps(rawJson: String): List<JarvisRoutineStep> {
        val cleaned = rawJson.trim()
        if (cleaned.isEmpty()) return emptyList()
        val arr = runCatching { JSONArray(cleaned) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<JarvisRoutineStep>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val rawTool = item.optString("tool").trim()
            if (rawTool.isEmpty()) continue
            val canonical = LiveToolRegistry.resolve(rawTool)?.name ?: rawTool
            if (canonical == "jarvis_routine") continue
            val argsStr = when {
                item.optJSONObject("args") != null -> item.optJSONObject("args")!!.toString()
                item.optString("argsJson").isNotBlank() -> item.optString("argsJson")
                else -> "{}"
            }
            out.add(JarvisRoutineStep(tool = canonical, argsJson = argsStr))
            if (out.size >= 12) break
        }
        return out
    }

    internal fun parseJsonObjectFromLlm(raw: String?): JSONObject? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val stripped = clean
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val direct = runCatching { JSONObject(stripped) }.getOrNull()
        if (direct != null) return direct
        val start = stripped.indexOf('{')
        val end = stripped.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return runCatching { JSONObject(stripped.substring(start, end + 1)) }.getOrNull()
        }
        return null
    }
}
