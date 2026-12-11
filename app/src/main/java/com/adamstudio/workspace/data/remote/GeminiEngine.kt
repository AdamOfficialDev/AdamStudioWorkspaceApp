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
    fun onGeneratedImage(
        mimeType: String,
        base64Data: String,
        fileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoute: String? = null,
        qaTarget: String? = null,
        qaRoundLabel: String? = null,
    ) {}
    fun onIncomplete(reason: String, retryable: Boolean) {}
    fun onFinish(usedModel: String, finishReason: String?)
    fun onError(message: String, retryable: Boolean)
}

class GeminiEngine(
    internal val keyPoolManager: KeyPoolCooldownManager,
    internal val gitHubClient: GitHubClient,
    internal val daytonaClient: DaytonaClient,
    internal val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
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
        "1. PLANNING & KONTRAK ARSITEKTUR: Di awal pembangunan/perubahan kode BARU (ketika belum ada `[ACTIVE EMERGENT BUILD PLAN]`), panggil `emergent_set_plan` dengan mengisi `filesContract` (daftar path file target), `architectureNotes` (tipe data bersama & struktur modul), `designContract` (palet warna hex/token, font pairing, & gaya visual bila ada UI), serta `apiContract` (endpoint & skema JSON bila ada API/data) agar konsisten di seluruh putaran. Jika `[ACTIVE EMERGENT BUILD PLAN]` sudah ada dengan task belum `completed`, DILARANG membuat ulang plan dari nol—langsung lanjutkan task tersisa via `emergent_update_task`.",
        "2. SCAFFOLD SEKALI (DILARANG MENULIS CONFIG SATU PER SATU):",
        "   - Untuk proyek/website baru dari nol (atau workspace belum punya package.json/config), WAJIB panggil `workspace_init_project` 1x di awal.",
        "   - DILARANG menulis `package.json`, `vite.config.*`, `tsconfig.json`, `tailwind.config.*`, `postcss.config.*`, atau `index.html` standar satu per satu.",
        "3. INSPECT: Gunakan `code_locate`, `code_outline`, `code_read_lines`, dan `workspace_read_files` secara terarah.",
        "4. BUILD MODULAR EFISIEN: Gunakan `workspace_write_files` (hingga 8 file paralel dalam 1 putaran) untuk membuat modul/komponen sekaligus, dan `workspace_patch_file` (mendukung array `patches` multi-hunk) untuk mengedit file yang sudah ada. Untuk app React baru gunakan entry src/App.tsx dan pecah komponen/types/hooks ke modul terpisah. Jika respons tool mengembalikan `impactedFiles`, periksa dan perbarui file pemanggil yang terpengaruh.",
        "5. PROGRESS TRACKING: Update progres setiap task via `emergent_update_task`.",
        "6. HARD VERIFICATION & CONDITIONAL VISUAL QA:",
        "   - WAJIB panggil `workspace_verify_project` setelah seluruh perubahan kode selesai (memeriksa import lokal, export, keamanan secret, anti-monolith, serta `tsc`/ESLint/`npm run build` di VM). Perhatikan juga array `warnings` & jika proyek memiliki script test di `package.json`, jalankan `sandbox_check_project(checkType=\"test\")`. Jika ada error diagnostik (`file:baris`), lakukan patch bedah terarah (maksimal 2-3 siklus repair) lalu verifikasi ulang.",
        "   - ATURAN PEMICU SCREENSHOT (KAPAN DIPANGGIL vs DILEWATI): Jangan memanggil `sandbox_capture_screenshot` di setiap giliran! Panggil HANYA jika Daytona VM aktif DAN memenuhi minimal satu kondisi berikut: (a) kamu membuat halaman/komponen UI web baru dari nol atau menambah fitur visual baru, (b) kamu mengubah tampilan/layout/CSS/Tailwind/komponen UI yang sudah ada (ambil `phase=\"before\"` sebelum mengedit UI agar ada bukti Before–After), (c) kamu menyelidiki bug rendering/tampilan/blank/responsive, atau (d) user secara eksplisit meminta screenshot, preview visual, atau audit UI.",
        "   - WAJIB LEWATI `sandbox_capture_screenshot` jika kamu hanya menjawab pertanyaan/analisis kode tanpa mengubah UI, atau hanya mengubah kode non-visual (backend/API route, database/schema, state/utils murni, config, atau unit test) tanpa dampak langsung pada tampilan.",
        "   - DISIPLIN VIEWPORT & PUTARAN CAPTURE: Secara default gunakan `viewports: [\"desktop\", \"mobile\"]` saja (hemat & fokus; tambahkan `\"tablet\"` HANYA jika sedang mengaudit layout tablet atau diminta user). Jangan memanggil `sandbox_capture_screenshot` berulang kali di sela-sela pengeditan kecil—cukup 1 pass `before` (jika mengedit UI yang sudah ada), selesaikan semua perbaikan visual terlebih dahulu, verifikasi build, lalu 1 pass `after` dengan target yang sama!",
        "   - ATURAN PINTAR SCREENSHOT TARGET (SAAT DIPANGGIL): Jika user meminta perbaikan atau audit pada section, komponen, tab, modal, atau rute tertentu (mis. 'Section A', 'Pricing', 'Footer', 'Tab Statistik', '/dashboard'), DILARANG memotret halaman atas (`scroll=0`) secara polos! Wajib isi `textTarget` / `selector` / `route` / `actions` / `scrollPercent` agar kamera Playwright langsung men-scroll/mengklik dan memotret tepat ke bagian tersebut. Gunakan parameter target (`route`, `selector`/`textTarget`, `actions`, `captureScope`) yang SAMA PERSIS antara `phase=\"before\"` (sebelum edit) dan `phase=\"after\"` (sesudah edit) agar perbandingan Before–After akurat.",
        "   - Jika belum tahu selector pastinya, baca array `discoveredSections` dari hasil `sandbox_capture_screenshot` lalu bidik targetnya dengan `selector`/`textTarget`.",
        "   - Jika hasil screenshot menunjukkan masalah nyata (`horizontalOverflowPx > 0`, `consoleErrors`/`pageErrors`, halaman blank, elemen terpotong/bertumpuk, atau tidak responsif): langsung perbaiki (maksimal 2 iterasi auto-fix visual), jalankan `workspace_verify_project`, lalu ambil `sandbox_capture_screenshot(..., phase=\"after\")` dengan target yang sama agar user melihat bukti Before–After dalam format WebP.",
        "   - Jika layout sudah bersih tanpa error teknis tetapi masih ada opsi penyempurnaan estetika atau user meminta konfirmasi terlebih dahulu, tampilkan temuan singkat dan tawarkan konfirmasi via `emergent_ask_clarification` sebelum mengubah tampilan.",
        "7. FINAL REPORT: Jangan tulis ulang semua kode ke chat; berikan ringkasan elegan fitur, file, hasil verifikasi/Build, dan hasil Visual QA yang benar-benar terverifikasi.",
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
            listOf(
                "[DAYTONA CLOUD SANDBOX AKTIF — MODE FULL-STACK VM]",
                "- Tool `sandbox_run_command`, `sandbox_check_project`, `sandbox_start_preview`, `sandbox_clone_github`, dan `sandbox_capture_screenshot` tersedia.",
                "- Kamu bebas memasang paket npm melalui `workspace_init_project(extraDependencies=...)` atau `sandbox_run_command(\"npm install ...\")`.",
                "- `workspace_verify_project` dan `sandbox_check_project` menjalankan cek TypeScript (`tsc --noEmit`), ESLint (bila terkonfigurasi), `npm run build`, atau test di dalam Daytona VM dengan output diagnostik terstruktur.",
                "- Gunakan `sandbox_capture_screenshot` (default Desktop 1440x900 & Mobile 390x844, otomatis WebP; Tablet hanya bila perlu) HANYA saat membangun/mengubah UI web, memeriksa bug tampilan, atau diminta user (lewati untuk tugas backend/logic/API/tanya-jawab murni). Hindari pemanggilan berulang sebelum selesai mengedit; fokus pada pass Before/After yang ringkas dan selalu bidik bagian relevan memakai `selector`, `textTarget`, `route`, `scrollPercent`, `captureScope`, dan `actions`.",
            ).joinToString("\n")
        } else if (isEmergent) {
            listOf(
                "[MODE PREVIEW WEBVIEW LOKAL — DAYTONA VM TIDAK AKTIF]",
                "- Karena Daytona VM belum aktif, Live Preview berjalan di WebView browser lokal Android.",
                "- DILARANG mengimpor library npm eksternal selain paket inti yang sudah tersedia (`react`, `react-dom`, `lucide-react`, `framer-motion`, `clsx`, `tailwind-merge`, `class-variance-authority`). Untuk grafik/animasi/utility lain, bangun dengan SVG/Canvas/CSS/React murni agar preview lokal langsung berjalan tanpa error.",
                "- Jika user meminta screenshot Chromium Desktop/Mobile di VM, jelaskan bahwa fitur tersebut membutuhkan `DAYTONA_API_KEY` diisi di Settings > Koneksi.",
            ).joinToString("\n")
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

        val latestUserMsg = messages.lastOrNull { it.role == "user" }
        val latestUserPrompt = latestUserMsg?.content.orEmpty()
        val hasVisualTarget = latestUserMsg?.visualTarget != null
        val hasImageReference = latestUserMsg?.attachments?.any {
            it.kind == "image" || it.mimeType.startsWith("image/", ignoreCase = true)
        } == true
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

        val skillRouting = AgentSkillRouter.route(
            builderMode = builderMode,
            latestUserPrompt = latestUserPrompt,
            workspace = currentWorkspace,
            githubProject = githubProject,
            hasVisualTarget = hasVisualTarget,
            hasImageReference = hasImageReference,
        )

        val sysPrompt = listOfNotNull(
            universalMasterSkill,
            if (isEmergent) emergentAgentSkill else null,
            skillRouting.systemSection.ifBlank { null },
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
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_delete_file",
            "sandbox_clone_github", "sandbox_run_command",
        )
        val readCache = HashMap<String, JSONObject>()
        var clarificationEmitted = false
        var wroteFilesInRun = false
        var verifiedSuccessfullyInRun = false
        var activeModel = model.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isEmergent) 28 else if (declarationsEnabled) 14 else 8
        var finalFinishReason: String? = null
        var hitMaxRounds = false
        var qaPairSeq = 0
        var qaCheckSeq = 0
        val runTag = (System.currentTimeMillis() % 100_000L).toString()
        val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>() // (modelTurnIdx, userToolRespTurnIdx)

        for (round in 0 until maxRounds) {
            if (!coroutineContext.isActive) throw CancellationException()
            compactOlderToolTurnsInPlace(
                workingContents = workingContents,
                toolTurnIndexPairs = toolTurnIndexPairs,
                keepRecentToolRounds = 2,
            )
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
            val modelTurnIdx = workingContents.length()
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

                val prevFilesSnapshot = when (fc.name) {
                    "workspace_write_file", "workspace_patch_file" -> {
                        val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                        if (singlePath.isNotBlank()) mapOf(singlePath to currentWorkspace?.files?.get(singlePath)?.content) else emptyMap()
                    }
                    "workspace_write_files" -> {
                        val arr = fc.args.optJSONArray("files")
                        buildMap {
                            if (arr != null) {
                                for (i in 0 until minOf(arr.length(), 8)) {
                                    val p = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
                                    if (p.isNotBlank()) put(p, currentWorkspace?.files?.get(p)?.content)
                                }
                            }
                        }
                    }
                    else -> emptyMap()
                }

                val cacheKey = "${fc.name}::${fc.args}"
                val startedAt = System.currentTimeMillis()
                val qaGroupOverride = if (fc.name == "sandbox_capture_screenshot" && fc.args.optString("comparisonGroup").isBlank()) {
                    val phase = fc.args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
                    val proj = currentWorkspace?.projectId?.takeIf { it.isNotBlank() } ?: "app"
                    when (phase) {
                        "before" -> {
                            qaPairSeq += 1
                            "qa-$proj-$runTag-r$qaPairSeq"
                        }
                        "after" -> {
                            val roundNo = qaPairSeq.coerceAtLeast(1)
                            "qa-$proj-$runTag-r$roundNo"
                        }
                        else -> {
                            qaCheckSeq += 1
                            "qa-$proj-$runTag-chk$qaCheckSeq"
                        }
                    }
                } else {
                    null
                }
                val execOutput: AgentToolResult = if (readOnlyTools.contains(fc.name) && readCache.containsKey(cacheKey)) {
                    AgentToolResult(true, readCache[cacheKey]!!)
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
                        qaComparisonGroupOverride = qaGroupOverride,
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
                        onScreenshotCaptured = { mime, b64, fileName, badge, viewport, group ->
                            callbacks.onGeneratedImage(
                                mimeType = mime,
                                base64Data = b64,
                                fileName = fileName,
                                badgeLabel = badge,
                                viewport = viewport,
                                comparisonGroup = group,
                            )
                        },
                        onScreenshotCapturedWithMeta = { mime, b64, fileName, badge, viewport, group, qaRoute, qaTarget, qaRoundLabel ->
                            callbacks.onGeneratedImage(
                                mimeType = mime,
                                base64Data = b64,
                                fileName = fileName,
                                badgeLabel = badge,
                                viewport = viewport,
                                comparisonGroup = group,
                                qaRoute = qaRoute,
                                qaTarget = qaTarget,
                                qaRoundLabel = qaRoundLabel,
                            )
                        },
                        onStatus = { msg -> callbacks.onStatus(msg) },
                    )
                }
                coroutineContext.ensureActive()

                if (execOutput.ok && fc.name in setOf("workspace_init_project", "workspace_write_file", "workspace_write_files", "workspace_patch_file")) {
                    wroteFilesInRun = true
                }
                verifiedSuccessfullyInRun = updateVerifiedStateAfterTool(
                    currentVerified = verifiedSuccessfullyInRun,
                    toolName = fc.name,
                    args = fc.args,
                    ok = execOutput.ok,
                    mutatingTools = mutatingTools,
                )

                if (readOnlyTools.contains(fc.name) && execOutput.ok) {
                    readCache[cacheKey] = execOutput.json
                }
                if (mutatingTools.contains(fc.name)) {
                    readCache.clear()
                }

                var diffLinesAgg: List<String>? = null
                var diffAddedAgg = 0
                var diffRemovedAgg = 0
                if (execOutput.ok && prevFilesSnapshot.isNotEmpty()) {
                    val combinedDiff = mutableListOf<String>()
                    for ((p, prevContent) in prevFilesSnapshot) {
                        val nextContent = currentWorkspace?.files?.get(p)?.content
                        if (nextContent != null && nextContent != prevContent) {
                            val d = WorkspaceGitEngine.generateUnifiedFileDiff(
                                path = p,
                                originalText = prevContent.orEmpty(),
                                modifiedText = nextContent,
                                status = if (prevContent == null) "added" else "modified",
                                maxDisplayLines = if (prevFilesSnapshot.size > 1) 24 else 70,
                            )
                            diffAddedAgg += d.addedLines
                            diffRemovedAgg += d.removedLines
                            if (combinedDiff.size < 72 && d.diffLines.isNotEmpty()) {
                                combinedDiff.addAll(d.diffLines.take(72 - combinedDiff.size))
                            }
                        }
                    }
                    if (combinedDiff.isNotEmpty()) diffLinesAgg = combinedDiff
                }

                val duration = System.currentTimeMillis() - startedAt
                val summaryText = execOutput.json.optString("summary")
                    .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                trace = trace.copy(
                    status = if (execOutput.ok) "done" else "error",
                    resultSummary = summaryText.take(140),
                    durationMs = duration,
                    diffLines = diffLinesAgg,
                    diffAdded = diffAddedAgg,
                    diffRemoved = diffRemovedAgg,
                )
                callbacks.onToolEvent(trace)

                responseParts.put(
                    JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", fc.name)
                            .put("response", JSONObject().put("result", execOutput.json)),
                    )
                )
                execOutput.multimodalImages.forEach { img ->
                    responseParts.put(JSONObject().put("text", img.caption))
                    responseParts.put(
                        JSONObject().put(
                            "inlineData",
                            JSONObject()
                                .put("mimeType", img.mimeType)
                                .put("data", img.base64Data),
                        )
                    )
                }
            }

            val userToolTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", responseParts)
            )
            toolTurnIndexPairs.add(modelTurnIdx to userToolTurnIdx)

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
        val verificationRequiredButMissing = wroteFilesInRun && !verifiedSuccessfullyInRun
        if (!clarificationEmitted && currentPlanSnapshot != null && currentPlanSnapshot.tasks.isNotEmpty()) {
            val allCompleted = currentPlanSnapshot.tasks.all { it.status == "completed" }
            val reconciledTasks = if (!allCompleted && wroteFilesInRun && verifiedSuccessfullyInRun && !hitMaxRounds && finalFinishReason == "STOP") {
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
                verificationRequiredButMissing -> "verifying"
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
            isEmergent && verificationRequiredButMissing -> {
                "Perubahan kode belum lolos verifikasi akhir (`workspace_verify_project`) — siap dilanjutkan untuk verifikasi & perbaikan." to false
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

    internal fun compactOlderToolTurnsInPlace(
        workingContents: JSONArray,
        toolTurnIndexPairs: List<Pair<Int, Int>>,
        keepRecentToolRounds: Int = 2,
    ) {
        val cutoff = toolTurnIndexPairs.size - keepRecentToolRounds
        if (cutoff <= 0) return

        for (i in 0 until cutoff) {
            val (modelIdx, userIdx) = toolTurnIndexPairs[i]
            val modelTurn = workingContents.optJSONObject(modelIdx)
            val modelParts = modelTurn?.optJSONArray("parts")
            if (modelParts != null) {
                for (pIdx in 0 until modelParts.length()) {
                    val fc = modelParts.optJSONObject(pIdx)?.optJSONObject("functionCall") ?: continue
                    val fnName = fc.optString("name")
                    val args = fc.optJSONObject("args") ?: continue
                    if (fnName == "workspace_write_file" && args.has("content")) {
                        val content = args.optString("content")
                        if (content.length > 300 && !content.startsWith("[pruned:")) {
                            val lines = content.count { it == '\n' } + 1
                            args.put("content", "[pruned: $lines baris, ${content.length} kar. — baca ulang via code_read_lines]")
                        }
                    } else if (fnName == "workspace_write_files") {
                        val arr = args.optJSONArray("files") ?: continue
                        for (fIdx in 0 until arr.length()) {
                            val item = arr.optJSONObject(fIdx) ?: continue
                            val content = item.optString("content")
                            if (content.length > 300 && !content.startsWith("[pruned:")) {
                                val lines = content.count { it == '\n' } + 1
                                item.put("content", "[pruned: $lines baris, ${content.length} kar.]")
                            }
                        }
                    }
                }
            }

            // Strip old screenshot inlineData blobs once the model has already processed them
            if (i < toolTurnIndexPairs.size - 1) {
                val userTurn = workingContents.optJSONObject(userIdx)
                val userParts = userTurn?.optJSONArray("parts")
                if (userParts != null) {
                    val keptParts = JSONArray()
                    for (pIdx in 0 until userParts.length()) {
                        val part = userParts.optJSONObject(pIdx) ?: continue
                        if (part.has("inlineData")) {
                            keptParts.put(JSONObject().put("text", "[Gambar screenshot WebP telah dievaluasi pada putaran sebelumnya]"))
                        } else {
                            keptParts.put(part)
                        }
                    }
                    userTurn.put("parts", keptParts)
                }
            }
        }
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

internal fun updateVerifiedStateAfterTool(
    currentVerified: Boolean,
    toolName: String,
    args: JSONObject,
    ok: Boolean,
    mutatingTools: Set<String> = setOf(
        "workspace_init_project", "workspace_write_file", "workspace_write_files",
        "workspace_patch_file", "workspace_delete_file",
        "sandbox_clone_github", "sandbox_run_command",
    ),
): Boolean {
    if (ok && toolName in mutatingTools) {
        return false
    }
    return when (toolName) {
        "workspace_verify_project" -> ok
        "sandbox_check_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase()
            when {
                !ok -> false
                checkType in setOf("all", "build", "") -> true
                else -> currentVerified
            }
        }
        else -> currentVerified
    }
}
