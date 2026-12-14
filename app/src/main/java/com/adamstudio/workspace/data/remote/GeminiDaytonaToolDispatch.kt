package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioImageCompressor
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun GeminiEngine.executeDaytonaAgentTool(
    name: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
    qaComparisonGroupOverride: String?,
    checkpointStore: WorkspaceCheckpointStore?,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onScreenshotCaptured: (
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
    ) -> Unit,
    onScreenshotCapturedWithMeta: ((
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
        qaRoute: String?,
        qaTarget: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> Unit)?,
    onStatus: (String) -> Unit,
): AgentToolResult? {
    return when (name) {
        "sandbox_clone_github" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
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
                val baseWs = ws.copy(
                    daytonaSandboxId = out.sandboxId,
                    vmBacked = true,
                    vmTotalFiles = out.totalFiles,
                )
                val nextWs = WorkspaceEngine.mergeWorkspaceFiles(
                    workspace = baseWs,
                    entries = out.files,
                    clearDeletedPaths = true,
                    replaceProjectFiles = true,
                ).copy(vmFileTree = out.allPaths)
                onWorkspaceUpdate(nextWs)
                checkpointStore?.saveCheckpoint("github-clone", nextWs, autoCreated = true)
            }
            AgentToolResult(
                out.ok,
                JSONObject().put("ok", out.ok).put("sandboxId", out.sandboxId).put("totalFiles", out.totalFiles).put("summary", out.message ?: "Clone selesai"),
            )
        }

        "sandbox_run_command" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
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
            if (exec.exitCode == 0 && !isReadOnlySandboxCommand(cmd)) {
                val knownHashes = nextWs.files.entries.associate { (path, file) ->
                    WorkspaceEngine.normalizeWorkspacePath(path) to daytonaClient.contentSha256Hex(file.content)
                }
                daytonaClient.pullTreeAndFiles(
                    sandboxId = sbId,
                    toolboxBaseUrl = exec.toolboxBaseUrl,
                    maxFiles = 500,
                    knownFileHashes = knownHashes,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).onSuccess { (allPaths, pulledFiles) ->
                    nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                    for ((p, content) in pulledFiles) {
                        val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                        if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                            daytonaClient.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), clean, content)
                            pulledCount += 1
                        }
                    }
                }
            }
            onWorkspaceUpdate(nextWs)
            AgentToolResult(
                exec.exitCode == 0,
                JSONObject()
                    .put("exitCode", exec.exitCode)
                    .put("syncedFromVm", pulledCount)
                    .put("output", exec.output.takeLast(6000))
                    .put("summary", if (pulledCount > 0) "Exit ${exec.exitCode} (+$pulledCount file sync)" else "Exit ${exec.exitCode}"),
            )
        }

        "sandbox_start_preview" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            val mode = args.optString("mode", "dev").trim().lowercase().ifBlank { "dev" }
            val filesToDeploy = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            if (mode == "production") {
                val alwaysOn = args.optBoolean("alwaysOn", true)
                val makePublic = args.optBoolean("makePublic", true)
                val startTunnel = args.optBoolean("startTunnel", false)
                onStatus("Menjalankan Direct Production Hosting Daytona port $port…")
                val status = daytonaClient.deployProductionHost(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    files = filesToDeploy,
                    deletedPaths = ws.deletedPaths,
                    port = port,
                    alwaysOn = alwaysOn,
                    makePublic = makePublic,
                    startTunnel = startTunnel,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (status.ok && !status.hostingUrl.isNullOrBlank()) {
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = status.sandboxId,
                            daytonaPreviewUrl = status.hostingUrl,
                            daytonaPreviewToken = status.previewToken,
                            selectedPort = port,
                            deployNonce = ws.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                            hostingMode = "production",
                            hostingAlwaysOn = alwaysOn,
                            hostingPublic = makePublic,
                            hostingTunnelUrl = status.tunnelUrl ?: ws.hostingTunnelUrl,
                        )
                    )
                }
                AgentToolResult(
                    status.ok,
                    JSONObject()
                        .put("ok", status.ok)
                        .put("mode", "production")
                        .put("previewUrl", status.hostingUrl)
                        .put("hostingUrl", status.hostingUrl)
                        .put("tunnelUrl", status.tunnelUrl)
                        .put("supervisorAlive", status.supervisorAlive)
                        .put("alwaysOn", status.alwaysOnEnabled)
                        .put("isPublic", status.isPublic)
                        .put("stackSummary", status.stackSummary)
                        .put("output", status.output?.takeLast(4000))
                        .put("summary", status.message ?: "Production Host"),
                )
            } else {
                onStatus("Menjalankan Daytona Live Preview port $port…")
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
                            deletedPaths = emptyList(),
                            hostingMode = "dev",
                        )
                    )
                }
                AgentToolResult(
                    out.ok,
                    JSONObject()
                        .put("ok", out.ok)
                        .put("mode", "dev")
                        .put("previewUrl", out.previewUrl)
                        .put("output", out.output?.takeLast(4000))
                        .put("summary", out.message ?: "Preview"),
                )
            }
        }

        "sandbox_check_project" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            val checkType = args.optString("checkType", "all").trim().lowercase().ifBlank { "all" }
            val customCmd = args.optString("command").trim()
            onStatus("Menjalankan check ($checkType) di Daytona VM…")
            val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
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
            val pathBootstrap = "export PATH=\"/usr/local/bin:\${'$'}HOME/.local/bin:\${'$'}PATH\"; " +
                "if ! command -v node >/dev/null 2>&1 && [ -s \"\${'$'}HOME/.nvm/nvm.sh\" ]; then . \"\${'$'}HOME/.nvm/nvm.sh\" >/dev/null 2>&1 || true; fi"
            val checkCmd = if (customCmd.isNotBlank()) {
                "$pathBootstrap\ncd ${'$'}HOME/adam-app\n$customCmd 2>&1"
            } else {
                val runTsc = checkType == "all" || checkType == "typecheck"
                val runLint = checkType == "all" || checkType == "lint"
                val runBuild = checkType == "all" || checkType == "build"
                val runTest = checkType == "test"
                buildString {
                    appendLine(pathBootstrap)
                    appendLine("cd ${'$'}HOME/adam-app")
                    appendLine(
                        "if [ ! -f package.json ] && [ -f requirements.txt ]; then " +
                            "PY_BIN=\"\${'$'}([ -x .venv/bin/python ] && echo .venv/bin/python || command -v python3 || command -v python)\"; " +
                            (if (runTsc || runLint || runBuild) "\"${'$'}PY_BIN\" -m compileall -q . 2>&1 || exit 2; " else "") +
                            (if (runTest) "if [ -x .venv/bin/pytest ] || command -v pytest >/dev/null 2>&1; then ( .venv/bin/pytest -q 2>&1 || pytest -q 2>&1 ) || exit 4; else echo 'NO_PYTEST'; fi; " else "") +
                            "echo \"__ADAM_CHECK_OK__\"; exit 0; fi"
                    )
                    appendLine(buildVmNpmSyncSnippet())
                    if (runTsc) {
                        appendLine("if [ -f tsconfig.app.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc -p tsconfig.app.json --noEmit 2>&1 || exit 2; if [ -f tsconfig.node.json ]; then ./node_modules/.bin/tsc -p tsconfig.node.json --noEmit 2>&1 || exit 2; fi; elif [ -f tsconfig.json ] && [ -x ./node_modules/.bin/tsc ]; then ./node_modules/.bin/tsc --noEmit 2>&1 || exit 2; fi")
                    }
                    if (runLint) {
                        appendLine("if [ -x ./node_modules/.bin/eslint ] && ls eslint.config.* .eslintrc* >/dev/null 2>&1; then ./node_modules/.bin/eslint . --quiet --format unix 2>&1 || exit 5; elif node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.lint?0:1)\" 2>/dev/null; then npm run lint 2>&1 || exit 5; fi")
                    }
                    if (runBuild) {
                        appendLine("if node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.build?0:1)\" 2>/dev/null; then npm run build 2>&1 || exit 3; ${buildVmBundleStatsSnippet()}; fi")
                    }
                    if (runTest) {
                        appendLine("if node -e \"const p=JSON.parse(require('fs').readFileSync('package.json','utf8'));process.exit(p.scripts&&p.scripts.test?0:1)\" 2>/dev/null; then CI=true npm test -- --watchAll=false --run 2>&1 || CI=true npm test 2>&1 || exit 4; else echo 'NO_TEST_SCRIPT'; fi")
                    }
                    appendLine("echo \"__ADAM_CHECK_OK__\"")
                }.trimIndent()
            }
            val exec = daytonaClient.execCommand(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                command = checkCmd,
                cwd = "\$HOME/adam-app",
                timeoutSec = 180,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val parsedDiagnostics = WorkspaceToolHelpers.parseProjectDiagnostics(exec.output)
            val bundleReport = WorkspaceToolHelpers.parseProductionBundleStats(exec.output)
            val passed = exec.exitCode == 0 && (customCmd.isNotBlank() || exec.output.contains("__ADAM_CHECK_OK__"))
            val nextBuildError = if (passed) {
                null
            } else {
                parsedDiagnostics.firstOrNull()?.let { "${it.file}:${it.line}: ${it.message}" }
                    ?: exec.output.takeLast(400).ifBlank { "Check $checkType gagal (exit ${exec.exitCode})" }
            }
            if (!ws.vmBacked || ws.daytonaSandboxId != sbId || ws.lastBuildError != nextBuildError) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId, vmBacked = true, lastBuildError = nextBuildError))
            }
            val diagArr = JSONArray().apply {
                parsedDiagnostics.forEach { d ->
                    put(
                        JSONObject()
                            .put("file", d.file)
                            .put("line", d.line)
                            .put("column", d.column)
                            .put("code", d.code ?: "")
                            .put("severity", d.severity)
                            .put("message", d.message)
                    )
                }
            }
            val bundleSuffix = bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
            val summary = if (passed) {
                "Check $checkType lolos$bundleSuffix"
            } else if (parsedDiagnostics.isNotEmpty()) {
                "Check $checkType gagal (${parsedDiagnostics.size} diagnostik)"
            } else {
                "Check $checkType gagal (exit ${exec.exitCode})"
            }
            val resultJson = JSONObject()
                .put("ok", passed)
                .put("checkType", checkType)
                .put("exitCode", exec.exitCode)
                .put("diagnosticCount", parsedDiagnostics.size)
                .put("diagnostics", diagArr)
                .put("output", exec.output.takeLast(5000))
                .put("summary", summary)
            if (bundleReport.available) {
                resultJson.put("bundleStats", bundleReport.toJson())
                bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let {
                    resultJson.put("bundleStatsSummary", it)
                }
            }
            AgentToolResult(passed, resultJson)
        }

        "sandbox_capture_screenshot" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Fitur screenshot Chromium VM membutuhkan Daytona VM aktif."),
                )
            }
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            val route = args.optString("route", "/").ifBlank { "/" }
            val phase = args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
            val compGroup = args.optString("comparisonGroup").trim().ifBlank {
                qaComparisonGroupOverride?.takeIf { it.isNotBlank() } ?: "qa-${ws.projectId ?: "app"}"
            }
            val fullPage = args.optBoolean("fullPage", false)
            val selector = args.optString("selector", "").trim().takeIf { it.isNotBlank() }
            val textTarget = args.optString("textTarget", "").trim().takeIf { it.isNotBlank() }
            val scrollPercent = if (args.has("scrollPercent")) args.optInt("scrollPercent", -1).takeIf { it in 0..100 } else null
            val captureScope = args.optString("captureScope", "auto").trim().lowercase().ifBlank { "auto" }
            val actionsList = args.optJSONArray("actions")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val type = obj.optString("type", "").trim().lowercase()
                    if (type.isBlank()) return@mapNotNull null
                    DaytonaScreenshotAction(
                        type = type,
                        selector = obj.optString("selector", "").trim().takeIf { it.isNotBlank() },
                        text = obj.optString("text", "").trim().takeIf { it.isNotBlank() },
                        value = if (obj.has("value")) obj.optString("value", "") else null,
                        ms = if (obj.has("ms")) obj.optInt("ms", 500) else null,
                    )
                }
            }.orEmpty()

            val vpArr = args.optJSONArray("viewports")
            val viewports = if (vpArr != null && vpArr.length() > 0) {
                (0 until vpArr.length()).mapNotNull { vpArr.optString(it).takeIf { s -> s.isNotBlank() } }
            } else {
                listOf("desktop", "mobile")
            }

            val targetHint = selector ?: textTarget ?: scrollPercent?.let { "scroll $it%" }
            onStatus(
                buildString {
                    append("Mengambil screenshot ${viewports.joinToString("+")} ($phase)")
                    if (targetHint != null) append(" • target: $targetHint")
                    append(" di Daytona VM…")
                },
            )
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            } else {
                emptyList()
            }
            val res = daytonaClient.capturePreviewScreenshots(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = filesToSync,
                deletedPaths = ws.deletedPaths,
                port = port,
                route = route,
                viewports = viewports,
                fullPage = fullPage,
                selector = selector,
                textTarget = textTarget,
                scrollPercent = scrollPercent,
                captureScope = captureScope,
                actions = actionsList,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (res.sandboxId != null && (!ws.vmBacked || ws.daytonaSandboxId != res.sandboxId)) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId, vmBacked = true))
            }
            if (!res.ok || res.captures.isEmpty()) {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", res.message ?: "Gagal menangkap screenshot.")
                        .put("output", res.output?.takeLast(1200).orEmpty())
                        .put("summary", res.message?.take(70) ?: "Screenshot gagal"),
                )
            }

            val phaseBadge = when (phase) {
                "before" -> "Before"
                "after" -> "After"
                else -> "Preview"
            }
            val metricsArr = JSONArray()
            val multimodalList = mutableListOf<AgentMultimodalImage>()
            var totalBytes = 0L

            for (cap in res.captures) {
                val webp = runCatching {
                    StudioImageCompressor.compressBase64ImageToWebp(
                        base64Data = cap.base64Data,
                        sourceMime = cap.mimeType,
                        maxLongestSidePx = 1600,
                        maxTargetBytes = 750_000,
                    )
                }.getOrNull()
                val finalMime = webp?.mimeType ?: cap.mimeType
                val finalB64 = webp?.base64 ?: cap.base64Data
                val finalSize = webp?.bytes?.size?.toLong() ?: ((cap.base64Data.length * 3L) / 4L)
                totalBytes += finalSize
                val ext = if (finalMime.equals("image/webp", ignoreCase = true)) "webp" else "jpg"
                val vpLabel = "${cap.viewport.replaceFirstChar { it.uppercase() }} ${cap.width}x${cap.height}"
                val fileName = "vm_${cap.viewport}_${phase}_${cap.width}x${cap.height}.$ext"
                val qaTargetLabel = cap.matchedTarget
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.replace(Regex("""\s+"""), " ")
                    ?.take(56)
                    ?: selector?.take(48)
                    ?: textTarget?.take(48)
                    ?: scrollPercent?.let { "Scroll $it%" }
                    ?: actionsList.lastOrNull()?.let { act -> act.text ?: act.selector }?.take(48)
                val qaRoundLabel = when (phase) {
                    "before" -> "Before Edit"
                    "after" -> "After Fix"
                    else -> if (qaTargetLabel != null) "Audit UI" else "Preview UI"
                }

                val qaMetricsBadge = buildString {
                    val issueBadges = mutableListOf<String>()
                    if (cap.horizontalOverflowPx > 0) issueBadges.add("Overflow ${cap.horizontalOverflowPx}px")
                    if (cap.brokenImageCount > 0) issueBadges.add("Img rusak ${cap.brokenImageCount}")
                    if (cap.clippedElementCount > 0) issueBadges.add("Clip ${cap.clippedElementCount}")
                    if (cap.unloadedFontCount > 0) issueBadges.add("Font err ${cap.unloadedFontCount}")
                    if (cap.wcagContrastIssueCount > 0) issueBadges.add("WCAG ${cap.wcagContrastIssueCount}")
                    if (cap.placeholderTextCount > 0) issueBadges.add("Placeholder ${cap.placeholderTextCount}")
                    if (cap.consoleErrors.isNotEmpty() || cap.pageErrors.isNotEmpty()) {
                        issueBadges.add("Err ${cap.consoleErrors.size + cap.pageErrors.size}")
                    }
                    if (issueBadges.isEmpty()) {
                        append("Overflow 0px • Img OK • Clip 0")
                    } else {
                        append(issueBadges.joinToString(" • "))
                    }
                    append(" • CLS ${String.format(java.util.Locale.US, "%.2f", cap.clsScore)}")
                    if (cap.loadTimeMs > 0L) append(" • ${cap.loadTimeMs}ms")
                }

                if (onScreenshotCapturedWithMeta != null) {
                    onScreenshotCapturedWithMeta.invoke(
                        finalMime,
                        finalB64,
                        fileName,
                        phaseBadge,
                        vpLabel,
                        "$compGroup:${cap.viewport}",
                        route,
                        qaTargetLabel,
                        qaRoundLabel,
                        qaMetricsBadge,
                    )
                } else {
                    onScreenshotCaptured(
                        finalMime,
                        finalB64,
                        fileName,
                        phaseBadge,
                        vpLabel,
                        "$compGroup:${cap.viewport}",
                    )
                }

                val targetDesc = cap.matchedTarget?.let { " | target=$it" }.orEmpty()
                val caption = "[Screenshot $phaseBadge • $vpLabel ($finalMime, ${finalSize / 1024} KB) | route=$route | mode=${cap.captureMode}$targetDesc | scrollY=${cap.scrollY}/${cap.documentHeight} | overflowPx=${cap.horizontalOverflowPx} | brokenImg=${cap.brokenImageCount} | clipped=${cap.clippedElementCount} | wcagLow=${cap.wcagContrastIssueCount} | cls=${cap.clsScore} | loadMs=${cap.loadTimeMs} | consoleErrors=${cap.consoleErrors.size} | pageErrors=${cap.pageErrors.size} | httpErrors=${cap.httpErrors.size}]"
                multimodalList.add(
                    AgentMultimodalImage(
                        mimeType = finalMime,
                        base64Data = finalB64,
                        caption = caption,
                    )
                )

                metricsArr.put(
                    JSONObject()
                        .put("viewport", cap.viewport)
                        .put("width", cap.width)
                        .put("height", cap.height)
                        .put("mimeType", finalMime)
                        .put("sizeBytes", finalSize)
                        .put("documentTitle", cap.documentTitle)
                        .put("captureMode", cap.captureMode)
                        .put("matchedTarget", cap.matchedTarget ?: "")
                        .put("scrollY", cap.scrollY)
                        .put("documentHeight", cap.documentHeight)
                        .put("horizontalOverflowPx", cap.horizontalOverflowPx)
                        .put("rootTextLength", cap.rootTextLength)
                        .put("brokenImageCount", cap.brokenImageCount)
                        .put("brokenImageUrls", JSONArray(cap.brokenImageUrls))
                        .put("emptySvgCount", cap.emptySvgCount)
                        .put("clippedElementCount", cap.clippedElementCount)
                        .put("clippedDetails", JSONArray(cap.clippedDetails))
                        .put("deadControlCount", cap.deadControlCount)
                        .put("missingLabelCount", cap.missingLabelCount)
                        .put("unloadedFontCount", cap.unloadedFontCount)
                        .put("wcagContrastIssueCount", cap.wcagContrastIssueCount)
                        .put("wcagContrastDetails", JSONArray(cap.wcagContrastDetails))
                        .put("placeholderTextCount", cap.placeholderTextCount)
                        .put("clsScore", cap.clsScore)
                        .put("loadTimeMs", cap.loadTimeMs)
                        .put("domNodeCount", cap.domNodeCount)
                        .put("heavyAssetCount", cap.heavyAssetCount)
                        .put("interactiveProbeNote", cap.interactiveProbeNote ?: "")
                        .put("domAuditWarnings", JSONArray(cap.domAuditWarnings))
                        .put("qaMetricsSummary", qaMetricsBadge)
                        .put("consoleErrors", JSONArray(cap.consoleErrors))
                        .put("pageErrors", JSONArray(cap.pageErrors))
                        .put("httpErrors", JSONArray(cap.httpErrors))
                        .put("actionErrors", JSONArray(cap.actionErrors))
                        .put("discoveredSections", JSONArray(cap.discoveredSections)),
                )
            }

            val hasIssues = res.captures.any {
                it.horizontalOverflowPx > 0 ||
                    it.consoleErrors.isNotEmpty() ||
                    it.pageErrors.isNotEmpty() ||
                    it.httpErrors.isNotEmpty() ||
                    it.actionErrors.isNotEmpty() ||
                    it.rootTextLength == 0 ||
                    it.brokenImageCount > 0 ||
                    it.emptySvgCount >= 2 ||
                    it.clippedElementCount > 0 ||
                    it.deadControlCount >= 2 ||
                    it.unloadedFontCount > 0 ||
                    it.wcagContrastIssueCount > 0 ||
                    it.placeholderTextCount > 0 ||
                    it.clsScore > 0.25
            }
            val firstSections = res.captures.firstOrNull { it.discoveredSections.isNotEmpty() }?.discoveredSections.orEmpty()
            val matchedSummary = res.captures.firstOrNull { !it.matchedTarget.isNullOrBlank() }?.matchedTarget
            val maxOverflow = res.captures.maxOfOrNull { it.horizontalOverflowPx } ?: 0
            val maxBrokenImg = res.captures.maxOfOrNull { it.brokenImageCount } ?: 0
            val maxCls = res.captures.maxOfOrNull { it.clsScore } ?: 0.0
            val avgLoadMs = res.captures.map { it.loadTimeMs }.filter { it > 0L }.average().takeIf { !it.isNaN() }?.toLong() ?: 0L
            val qaAuditHeadline = "overflow=${maxOverflow}px, brokenImg=$maxBrokenImg, cls=${String.format(java.util.Locale.US, "%.2f", maxCls)}" +
                if (avgLoadMs > 0L) ", load=${avgLoadMs}ms" else ""
            val resultJson = JSONObject()
                .put("ok", true)
                .put("phase", phase)
                .put("route", route)
                .put("comparisonGroup", compGroup)
                .put("matchedTarget", matchedSummary ?: "")
                .put("discoveredSections", JSONArray(firstSections))
                .put("hasVisualOrRuntimeIssues", hasIssues)
                .put("qaAuditHeadline", qaAuditHeadline)
                .put("captures", metricsArr)
                .put("summary", "$phaseBadge ${res.captures.size} viewport WebP (${totalBytes / 1024} KB) • $qaAuditHeadline${matchedSummary?.let { " • $it" }.orEmpty()}")
            AgentToolResult(true, resultJson, multimodalList)
        }

        "sandbox_read_logs" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Pembacaan log server membutuhkan Daytona VM aktif."),
                )
            }
            val lines = args.optInt("lines", 120).coerceIn(10, 400)
            val source = args.optString("source", "all").trim().lowercase().ifBlank { "all" }
            onStatus("Membaca log server ($source, $lines baris terakhir) di Daytona VM…")
            val res = daytonaClient.readServerLogs(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                lines = lines,
                source = source,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (res.sandboxId != null && (!ws.vmBacked || ws.daytonaSandboxId != res.sandboxId)) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId, vmBacked = true))
            }
            val extraObj = JSONObject().apply {
                res.extraLogs.forEach { (k, v) -> put(k, v) }
            }
            AgentToolResult(
                res.ok,
                JSONObject()
                    .put("ok", res.ok)
                    .put("serverAlive", res.serverAlive)
                    .put("activePids", JSONArray(res.activePids))
                    .put("listeningPorts", JSONArray(res.listeningPorts))
                    .put("devLogTail", res.devLogTail)
                    .put("extraLogs", extraObj)
                    .put("summary", res.message ?: "Log VM dibaca"),
            )
        }

        "sandbox_e2e_verify" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(
                    false,
                    JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Verifikasi E2E browser & API lokal membutuhkan Daytona VM aktif."),
                )
            }
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
            val apiPort = if (args.has("apiPort")) args.optInt("apiPort", port).coerceIn(1024, 65535) else null
            val route = args.optString("route", "/").ifBlank { "/" }
            val mode = args.optString("mode", "auto").trim().lowercase().ifBlank { "auto" }
            val viewports = buildList {
                args.optJSONArray("viewports")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
                if (isEmpty() && args.has("viewport")) {
                    args.optString("viewport", "").trim().lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
                }
                if (isEmpty()) add("desktop")
            }
            val failOnBrowserErrors = args.optBoolean("failOnBrowserErrors", true)
            val failOnDomIssues = args.optBoolean("failOnDomIssues", true)
            fun JSONObject.optCleanStr(key: String): String? =
                if (has(key) && !isNull(key)) optString(key, "").trim().takeIf { it.isNotBlank() } else null

            val steps = args.optJSONArray("steps")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val t = o.optCleanStr("type")?.lowercase() ?: return@mapNotNull null
                    DaytonaE2eStep(
                        type = t,
                        selector = o.optCleanStr("selector"),
                        text = o.optCleanStr("text"),
                        value = if (o.has("value") && !o.isNull("value")) o.optString("value", "") else null,
                        ms = if (o.has("ms") && !o.isNull("ms")) o.optInt("ms", 500) else null,
                    )
                }
            }.orEmpty()
            val assertions = args.optJSONArray("assertions")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val t = o.optCleanStr("type") ?: return@mapNotNull null
                    DaytonaE2eAssertion(
                        type = t,
                        selector = o.optCleanStr("selector"),
                        text = o.optCleanStr("text"),
                        expected = if (o.has("expected") && !o.isNull("expected")) o.optString("expected", "") else null,
                    )
                }
            }.orEmpty()
            val apiChecks = args.optJSONArray("apiChecks")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val p = o.optCleanStr("path") ?: return@mapNotNull null
                    val hdrMap = buildMap {
                        val hObj = o.optJSONObject("headers")
                        if (hObj != null) {
                            val keys = hObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                put(k, hObj.optString(k, ""))
                            }
                        }
                    }
                    val hasKeysList = o.optJSONArray("jsonHasKeys")?.let { kArr ->
                        (0 until kArr.length()).mapNotNull { kIdx -> kArr.optString(kIdx).trim().takeIf { it.isNotBlank() } }
                    }.orEmpty()
                    val jsonContainsRaw = when (val jc = o.opt("jsonContains")) {
                        is JSONObject -> jc.toString()
                        is String -> jc.trim().takeIf { it.isNotBlank() }
                        else -> null
                    }
                    val extractMap = buildMap {
                        val eObj = o.optJSONObject("extract")
                        if (eObj != null) {
                            val keys = eObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val v = eObj.optString(k, "").trim()
                                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                            }
                        }
                    }
                    DaytonaE2eApiCheck(
                        method = o.optCleanStr("method")?.uppercase() ?: "GET",
                        path = p,
                        expectedStatus = if (o.has("expectedStatus") && !o.isNull("expectedStatus")) o.optInt("expectedStatus", 200) else 200,
                        bodyContains = o.optCleanStr("bodyContains"),
                        jsonBody = o.optCleanStr("jsonBody"),
                        headers = hdrMap,
                        jsonHasKeys = hasKeysList,
                        jsonContains = jsonContainsRaw,
                        extract = extractMap,
                    )
                }
            }.orEmpty()

            onStatus("Menjalankan verifikasi E2E & API ($route) di Daytona VM…")
            val filesToSync = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
            } else {
                emptyList()
            }
            val res = daytonaClient.verifyE2eInSandbox(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = filesToSync,
                deletedPaths = ws.deletedPaths,
                port = port,
                apiPort = apiPort,
                route = route,
                mode = mode,
                viewports = viewports,
                steps = steps,
                assertions = assertions,
                apiChecks = apiChecks,
                failOnBrowserErrors = failOnBrowserErrors,
                failOnDomIssues = failOnDomIssues,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (res.sandboxId != null && (!ws.vmBacked || ws.daytonaSandboxId != res.sandboxId)) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId, vmBacked = true))
            }

            var autoServerLogTail: String? = null
            var autoListeningPorts: List<Int> = emptyList()
            val isPreFlightValidationFailure = res.message?.contains("tidak valid", ignoreCase = true) == true &&
                res.httpErrors.isEmpty() && res.pageErrors.isEmpty()
            val shouldPullFailureLogs = !res.ok && !isPreFlightValidationFailure && !res.sandboxId.isNullOrBlank() && (
                res.failedApiChecks > 0 ||
                    res.httpErrors.any { it.contains(" 5") || it.startsWith("5") } ||
                    res.pageErrors.isNotEmpty() ||
                    res.message?.contains("Dev server gagal", ignoreCase = true) == true
                )
            if (shouldPullFailureLogs) {
                val logsRes = runCatching {
                    daytonaClient.readServerLogs(
                        sandboxId = res.sandboxId,
                        projectId = ws.projectId.orEmpty(),
                        lines = 50,
                        source = "all",
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                }.getOrNull()
                if (logsRes != null && logsRes.ok) {
                    autoListeningPorts = logsRes.listeningPorts
                    val combinedLogs = buildString {
                        if (logsRes.devLogTail.isNotBlank()) appendLine(logsRes.devLogTail.takeLast(1800))
                        logsRes.extraLogs.entries.take(2).forEach { (k, v) ->
                            appendLine("--- $k ---")
                            appendLine(v.takeLast(1000))
                        }
                    }.trim()
                    if (combinedLogs.isNotBlank()) autoServerLogTail = combinedLogs.takeLast(2600)
                }
            }

            val resArr = JSONArray().apply {
                res.results.forEach { item ->
                    put(
                        JSONObject()
                            .put("kind", item.kind)
                            .put("target", item.target)
                            .put("passed", item.passed)
                            .put("detail", item.detail),
                    )
                }
            }
            val respJson = JSONObject()
                .put("ok", res.ok)
                .put("url", res.url)
                .put("browserRan", res.browserRan)
                .put("viewportsTested", JSONArray(res.viewportsTested))
                .put("passedAssertions", res.passedAssertions)
                .put("failedAssertions", res.failedAssertions)
                .put("passedApiChecks", res.passedApiChecks)
                .put("failedApiChecks", res.failedApiChecks)
                .put("results", resArr)
                .put("consoleErrors", JSONArray(res.consoleErrors))
                .put("pageErrors", JSONArray(res.pageErrors))
                .put("httpErrors", JSONArray(res.httpErrors))
                .put("actionErrors", JSONArray(res.actionErrors))
                .put("pageTextPreview", res.pageTextPreview)
                .put("brokenImageCount", res.brokenImageCount)
                .put("clippedElementCount", res.clippedElementCount)
                .put("horizontalOverflowPx", res.horizontalOverflowPx)
                .put("wcagContrastIssueCount", res.wcagContrastIssueCount)
                .put("placeholderTextCount", res.placeholderTextCount)
                .put("clsScore", res.clsScore)
                .put("loadTimeMs", res.loadTimeMs)
                .put("domAuditWarnings", JSONArray(res.domAuditWarnings))
                .put("output", res.output?.takeLast(1200).orEmpty())
                .put("summary", res.message ?: if (res.ok) "E2E lolos" else "E2E gagal")
            if (!autoServerLogTail.isNullOrBlank()) {
                respJson.put("serverLogTail", autoServerLogTail)
            }
            if (autoListeningPorts.isNotEmpty()) {
                respJson.put("listeningPorts", JSONArray(autoListeningPorts))
            }
            AgentToolResult(res.ok, respJson)
        }

        else -> null
    }
}
