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
    allowGradients: Boolean = true,
    allowMultiStopGradients: Boolean = false,
    renderCacheDir: java.io.File? = null,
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
    onMediaFileGenerated: ((
        mimeType: String,
        filePath: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> String?)? = null,
    onStatus: (String) -> Unit,
): AgentToolResult? {
    return when (name) {
        "sandbox_clone_github" -> {
            if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            val forceReset = args.optBoolean("forceReset", false)
            if (!forceReset && ws.vmBacked && (ws.files.isNotEmpty() || ws.vmFileTree.isNotEmpty())) {
                val existingTotal = maxOf(ws.vmTotalFiles, ws.vmFileTree.size, ws.files.size)
                return AgentToolResult(
                    true,
                    JSONObject()
                        .put("ok", true)
                        .put("skipped", true)
                        .put("sandboxId", ws.daytonaSandboxId.orEmpty())
                        .put("totalFiles", existingTotal)
                        .put("summary", "Repo sudah tersinkron di Daytona VM ($existingTotal file). Gunakan forceReset=true hanya jika ingin clone ulang."),
                )
            }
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
            val rawCwd = args.optString("cwd", "").trim()
            val cleanCwd = sanitizeVmSubdir(rawCwd)
                ?: return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Path cwd tidak valid: '$rawCwd'. Gunakan path relatif di dalam ~/adam-app.")
                        .put("summary", "cwd tidak valid"),
                )
            val timeoutSec = args.optInt("timeoutSec", 120).coerceIn(10, 300)
            val readOnlyCmd = isReadOnlySandboxCommand(cmd)
            onStatus("Menjalankan di Daytona VM: ${cmd.take(50)}…")
            val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
            val shouldSyncBeforeRun = !readOnlyCmd || !ws.vmBacked || ws.deletedPaths.isNotEmpty()
            val filesToSync = if (shouldSyncBeforeRun && ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
            } else {
                emptyList()
            }
            val tb = if (shouldSyncBeforeRun && (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty())) {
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
            val targetCwd = if (cleanCwd == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$cleanCwd"
            val wrappedCmd = buildString {
                appendLine(DAYTONA_PATH_BOOTSTRAP)
                appendLine("[ -d \"\$HOME/adam-app/.venv/bin\" ] && export PATH=\"\$HOME/adam-app/.venv/bin:\$PATH\"")
                appendLine("[ -d .venv/bin ] && export PATH=\"\$PWD/.venv/bin:\$PATH\"")
                append(cmd)
            }
            val exec = daytonaClient.execCommand(
                sandboxId = sbId,
                toolboxBaseUrl = tb,
                command = wrappedCmd,
                cwd = targetCwd,
                timeoutSec = timeoutSec,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val didSyncFiles = shouldSyncBeforeRun && (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty())
            var nextWs = ws.copy(
                daytonaSandboxId = sbId,
                vmBacked = if (didSyncFiles) true else ws.vmBacked,
                deletedPaths = if (shouldSyncBeforeRun) emptyList() else ws.deletedPaths,
            )
            var pulledCount = 0
            if (!readOnlyCmd) {
                val knownHashes = nextWs.files.entries
                    .filter { (path, file) -> !isBinaryMediaDataUri(path, file.content) }
                    .associate { (path, file) ->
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
                    .put("cwd", cleanCwd)
                    .put("syncedFromVm", pulledCount)
                    .put("output", exec.output.takeLast(6000))
                    .put("summary", if (pulledCount > 0) "Exit ${exec.exitCode} (+$pulledCount file sync)" else "Exit ${exec.exitCode}"),
            )
        }

        "sandbox_server" -> {
            val action = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("mode").equals("production", ignoreCase = true)) "start_production" else "start_dev"
            }
            when (action) {
                "start_dev" -> runSandboxStartPreview(
                    args = JSONObject(args.toString()).put("mode", "dev"),
                    ws = ws,
                    settings = settings,
                    onWorkspaceUpdate = onWorkspaceUpdate,
                    onStatus = onStatus,
                )
                "start_production" -> runSandboxStartPreview(
                    args = JSONObject(args.toString()).put("mode", "production"),
                    ws = ws,
                    settings = settings,
                    onWorkspaceUpdate = onWorkspaceUpdate,
                    onStatus = onStatus,
                )
                "status", "restart", "stop", "tunnel" -> runSandboxProcessControl(
                    action = action,
                    args = args,
                    ws = ws,
                    settings = settings,
                    onWorkspaceUpdate = onWorkspaceUpdate,
                    onStatus = onStatus,
                )
                else -> AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Action sandbox_server tidak dikenal: '$action'. Gunakan start_dev, start_production, status, restart, stop, atau tunnel.")
                        .put("summary", "Action server tidak valid"),
                )
            }
        }

        "sandbox_start_preview" -> runSandboxStartPreview(
            args = args,
            ws = ws,
            settings = settings,
            onWorkspaceUpdate = onWorkspaceUpdate,
            onStatus = onStatus,
        )

        "sandbox_check_project" -> runSandboxCheckProject(
            args = args,
            ws = ws,
            settings = settings,
            onWorkspaceUpdate = onWorkspaceUpdate,
            onStatus = onStatus,
        )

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
            val auditVariants = args.optBoolean("auditVariants", true)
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
                allowGradients = allowGradients,
                allowMultiStopGradients = allowMultiStopGradients,
                auditVariants = auditVariants,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val nextPreviewUrl = res.previewUrl?.takeIf { it.isNotBlank() } ?: ws.daytonaPreviewUrl
            val nextPreviewToken = if (!res.previewUrl.isNullOrBlank()) res.previewToken else ws.daytonaPreviewToken
            val previewChanged = !res.previewUrl.isNullOrBlank() &&
                (res.previewUrl != ws.daytonaPreviewUrl || res.previewToken != ws.daytonaPreviewToken || ws.selectedPort != port)
            val nextHostingMode = res.hostingMode?.takeIf { it.isNotBlank() } ?: ws.hostingMode.ifBlank { "dev" }
            if (res.sandboxId != null && (
                    ws.daytonaSandboxId != res.sandboxId ||
                        previewChanged ||
                        (res.ok && (!ws.vmBacked || ws.deletedPaths.isNotEmpty()))
                    )
            ) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = res.sandboxId,
                        daytonaPreviewUrl = nextPreviewUrl,
                        daytonaPreviewToken = nextPreviewToken,
                        selectedPort = if (!res.previewUrl.isNullOrBlank()) port else ws.selectedPort,
                        deployNonce = if (previewChanged) ws.deployNonce + 1 else ws.deployNonce,
                        vmBacked = if (res.ok || !res.previewUrl.isNullOrBlank()) true else ws.vmBacked,
                        deletedPaths = if (res.ok) emptyList() else ws.deletedPaths,
                        hostingMode = if (!res.previewUrl.isNullOrBlank()) nextHostingMode else ws.hostingMode,
                    ),
                )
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
                    if (cap.distortedImageCount > 0) issueBadges.add("Img distorsi ${cap.distortedImageCount}")
                    if (cap.overlapIssueCount > 0) issueBadges.add("Overlap ${cap.overlapIssueCount}")
                    if (cap.smallTapTargetCount > 0) issueBadges.add("Tap<44px ${cap.smallTapTargetCount}")
                    if (cap.clippedElementCount > 0) issueBadges.add("Clip ${cap.clippedElementCount}")
                    if (cap.unloadedFontCount > 0) issueBadges.add("Font err ${cap.unloadedFontCount}")
                    if (cap.wcagContrastIssueCount > 0) issueBadges.add("WCAG ${cap.wcagContrastIssueCount}")
                    if (cap.placeholderTextCount > 0) issueBadges.add("Placeholder ${cap.placeholderTextCount}")
                    if (cap.rawHtmlControlCount > 0) issueBadges.add("RawHTML ${cap.rawHtmlControlCount}")
                    if (cap.stuckHiddenCount > 0) issueBadges.add("StuckHidden ${cap.stuckHiddenCount}")
                    if (!allowGradients && cap.gradientCount > 0) issueBadges.add("Gradasi ${cap.gradientCount}")
                    if (!allowMultiStopGradients && cap.garishGradientCount > 0) issueBadges.add("Gradasi>=3 ${cap.garishGradientCount}")
                    if (!cap.hasCustomScrollbar) issueBadges.add("OS-Scrollbar")
                    if (cap.maxLongTaskMs >= 200 || cap.longTaskCount >= 3) issueBadges.add("Jank ${cap.maxLongTaskMs}ms")
                    if (cap.consoleErrors.isNotEmpty() || cap.pageErrors.isNotEmpty()) {
                        issueBadges.add("Err ${cap.consoleErrors.size + cap.pageErrors.size}")
                    }
                    if (issueBadges.isEmpty()) {
                        append("Overflow 0px • Img OK • Clip 0")
                    } else {
                        append(issueBadges.joinToString(" • "))
                    }
                    append(" • CLS ${String.format(java.util.Locale.US, "%.2f", cap.clsScore)}")
                    if (cap.lcpMs > 0L) append(" • LCP ${cap.lcpMs}ms")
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
                val caption = "[Screenshot $phaseBadge • $vpLabel ($finalMime, ${finalSize / 1024} KB) | route=$route | mode=${cap.captureMode}$targetDesc | scrollY=${cap.scrollY}/${cap.documentHeight} | overflowPx=${cap.horizontalOverflowPx} | brokenImg=${cap.brokenImageCount} | distortedImg=${cap.distortedImageCount} | overlap=${cap.overlapIssueCount} | smallTap=${cap.smallTapTargetCount} | clipped=${cap.clippedElementCount} | wcagLow=${cap.wcagContrastIssueCount} | stuckHidden=${cap.stuckHiddenCount} | cls=${cap.clsScore} | lcpMs=${cap.lcpMs} | longTasks=${cap.longTaskCount}(max=${cap.maxLongTaskMs}ms) | loadMs=${cap.loadTimeMs} | consoleErrors=${cap.consoleErrors.size} | pageErrors=${cap.pageErrors.size} | httpErrors=${cap.httpErrors.size}]"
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
                        .put("distortedImageCount", cap.distortedImageCount)
                        .put("smallTapTargetCount", cap.smallTapTargetCount)
                        .put("overlapIssueCount", cap.overlapIssueCount)
                        .put("emptySvgCount", cap.emptySvgCount)
                        .put("clippedElementCount", cap.clippedElementCount)
                        .put("clippedDetails", JSONArray(cap.clippedDetails))
                        .put("deadControlCount", cap.deadControlCount)
                        .put("missingLabelCount", cap.missingLabelCount)
                        .put("unloadedFontCount", cap.unloadedFontCount)
                        .put("wcagContrastIssueCount", cap.wcagContrastIssueCount)
                        .put("wcagContrastDetails", JSONArray(cap.wcagContrastDetails))
                        .put("placeholderTextCount", cap.placeholderTextCount)
                        .put("rawHtmlControlCount", cap.rawHtmlControlCount)
                        .put("gradientCount", if (allowGradients) 0 else cap.gradientCount)
                        .put("garishGradientCount", if (allowMultiStopGradients) 0 else cap.garishGradientCount)
                        .put("stuckHiddenCount", cap.stuckHiddenCount)
                        .put("hasCustomScrollbar", cap.hasCustomScrollbar)
                        .put("clsScore", cap.clsScore)
                        .put("loadTimeMs", cap.loadTimeMs)
                        .put("lcpMs", cap.lcpMs)
                        .put("longTaskCount", cap.longTaskCount)
                        .put("maxLongTaskMs", cap.maxLongTaskMs)
                        .put("domNodeCount", cap.domNodeCount)
                        .put("heavyAssetCount", cap.heavyAssetCount)
                        .put("interactiveProbeNote", cap.interactiveProbeNote ?: "")
                        .put("themeProbeNote", cap.themeProbeNote ?: "")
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
                    it.distortedImageCount > 0 ||
                    it.overlapIssueCount > 0 ||
                    it.emptySvgCount >= 2 ||
                    it.clippedElementCount > 0 ||
                    it.deadControlCount >= 2 ||
                    it.unloadedFontCount > 0 ||
                    it.wcagContrastIssueCount > 0 ||
                    it.placeholderTextCount > 0 ||
                    it.rawHtmlControlCount > 0 ||
                    it.stuckHiddenCount > 0 ||
                    (!allowGradients && it.gradientCount > 0) ||
                    (!allowMultiStopGradients && it.garishGradientCount > 0) ||
                    !it.hasCustomScrollbar ||
                    it.clsScore > 0.25 ||
                    it.maxLongTaskMs >= 200 ||
                    it.longTaskCount >= 3
            }
            val firstSections = res.captures.firstOrNull { it.discoveredSections.isNotEmpty() }?.discoveredSections.orEmpty()
            val matchedSummary = res.captures.firstOrNull { !it.matchedTarget.isNullOrBlank() }?.matchedTarget
            val maxOverflow = res.captures.maxOfOrNull { it.horizontalOverflowPx } ?: 0
            val maxBrokenImg = res.captures.maxOfOrNull { it.brokenImageCount } ?: 0
            val maxCls = res.captures.maxOfOrNull { it.clsScore } ?: 0.0
            val maxLcp = res.captures.maxOfOrNull { it.lcpMs } ?: 0L
            val avgLoadMs = res.captures.map { it.loadTimeMs }.filter { it > 0L }.average().takeIf { !it.isNaN() }?.toLong() ?: 0L
            val qaAuditHeadline = "overflow=${maxOverflow}px, brokenImg=$maxBrokenImg, cls=${String.format(java.util.Locale.US, "%.2f", maxCls)}" +
                (if (maxLcp > 0L) ", lcp=${maxLcp}ms" else "") +
                (if (avgLoadMs > 0L) ", load=${avgLoadMs}ms" else "")
            val critiqueDirective = if (phase == "before" || phase == "check" || hasIssues) {
                "Evaluasi visual screenshot secara perfeksionis (bukan sekadar metrik hijau): cek apakah tipografi, depth, spacing, custom controls, dan micro-interaction sudah berkelas flagship. Bila terasa masih datar/standar atau butuh komponen kaya fitur (chart, tabel, motion, popover/drawer/toast), kamu bebas penuh memasang library via `sandbox_install_packages` lalu polish sebelum screenshot `after`."
            } else {
                ""
            }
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
                .apply {
                    if (!res.previewUrl.isNullOrBlank()) {
                        put("previewUrl", res.previewUrl)
                    }
                    if (critiqueDirective.isNotBlank()) {
                        put("perfectionistVisualDirective", critiqueDirective)
                    }
                }
                .put(
                    "summary",
                    "$phaseBadge ${res.captures.size} viewport ${if (multimodalList.any { it.mimeType.contains("webp", true) }) "WebP" else "JPEG"} (${totalBytes / 1024} KB) • $qaAuditHeadline${matchedSummary?.let { " • $it" }.orEmpty()}",
                )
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
            if (res.sandboxId != null && ws.daytonaSandboxId != res.sandboxId) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId))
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
            val stopOnActionError = args.optBoolean("stopOnActionError", true)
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
                        assertType = o.optCleanStr("assertType"),
                        expected = if (o.has("expected") && !o.isNull("expected")) o.optString("expected", "") else null,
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
                stopOnActionError = stopOnActionError,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            val nextPreviewUrl = res.previewUrl?.takeIf { it.isNotBlank() } ?: ws.daytonaPreviewUrl
            val nextPreviewToken = if (!res.previewUrl.isNullOrBlank()) res.previewToken else ws.daytonaPreviewToken
            val previewChanged = !res.previewUrl.isNullOrBlank() &&
                (res.previewUrl != ws.daytonaPreviewUrl || res.previewToken != ws.daytonaPreviewToken || ws.selectedPort != port)
            val nextHostingMode = res.hostingMode?.takeIf { it.isNotBlank() } ?: ws.hostingMode.ifBlank { "dev" }
            if (res.sandboxId != null && (
                    ws.daytonaSandboxId != res.sandboxId ||
                        previewChanged ||
                        (res.ok && (!ws.vmBacked || ws.deletedPaths.isNotEmpty()))
                    )
            ) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = res.sandboxId,
                        daytonaPreviewUrl = nextPreviewUrl,
                        daytonaPreviewToken = nextPreviewToken,
                        selectedPort = if (!res.previewUrl.isNullOrBlank()) port else ws.selectedPort,
                        deployNonce = if (previewChanged) ws.deployNonce + 1 else ws.deployNonce,
                        vmBacked = if (res.ok || !res.previewUrl.isNullOrBlank()) true else ws.vmBacked,
                        deletedPaths = if (res.ok) emptyList() else ws.deletedPaths,
                        hostingMode = if (!res.previewUrl.isNullOrBlank()) nextHostingMode else ws.hostingMode,
                    ),
                )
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
                .apply {
                    if (!res.previewUrl.isNullOrBlank()) {
                        put("previewUrl", res.previewUrl)
                    }
                }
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
                .put("rawHtmlControlCount", res.rawHtmlControlCount)
                .put("hasCustomScrollbar", res.hasCustomScrollbar)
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

        "sandbox_env" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            }
            val action = args.optString("action", "list").trim().lowercase()
            val targetFile = args.optString("targetFile", ".env").ifBlank { ".env" }
            val varsMap = buildMap<String, String> {
                val obj = args.optJSONObject("vars")
                if (obj != null) {
                    val keysIter = obj.keys()
                    while (keysIter.hasNext()) {
                        val k = keysIter.next()
                        if (!obj.isNull(k)) put(k, obj.optString(k, ""))
                    }
                }
            }
            val keysList = buildList<String> {
                val arr = args.optJSONArray("keys")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            onStatus("Mengelola $targetFile ($action) di Daytona VM…")
            val res = daytonaClient.manageSandboxEnv(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                action = action,
                targetFile = targetFile,
                vars = varsMap,
                keys = keysList,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            res.fold(
                onSuccess = { json ->
                    val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() }
                    if (sbId != null && ws.daytonaSandboxId != sbId) {
                        onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId))
                    }
                    AgentToolResult(json.optBoolean("ok", true), json)
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", e.message ?: "Gagal mengelola .env di VM")
                            .put("summary", e.message?.take(80) ?: "Env gagal"),
                    )
                },
            )
        }

        "sandbox_process_control" -> runSandboxProcessControl(
            action = args.optString("action", "status").trim().lowercase(),
            args = args,
            ws = ws,
            settings = settings,
            onWorkspaceUpdate = onWorkspaceUpdate,
            onStatus = onStatus,
        )

        "sandbox_install_packages" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            }
            val manager = args.optString("manager", "npm").trim().lowercase()
            val dev = args.optBoolean("dev", false)
            val subdir = args.optString("subdir", "").trim()
            val pkgs = buildList {
                val arr = args.optJSONArray("packages")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            onStatus("Menginstal ${pkgs.size} paket ($manager) di Daytona VM…")
            val res = daytonaClient.installPackagesInSandbox(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                manager = manager,
                packages = pkgs,
                dev = dev,
                subdir = subdir,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            res.fold(
                onSuccess = { json ->
                    val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() } ?: ws.daytonaSandboxId
                    val manifestPath = WorkspaceEngine.normalizeWorkspacePath(json.optString("manifestPath"))
                    val manifestContent = json.optString("manifestContent")
                    var nextWs = ws.copy(daytonaSandboxId = sbId)
                    if (json.optBoolean("ok", false) && manifestPath.isNotBlank() && manifestContent.isNotBlank()) {
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, manifestPath, manifestContent)
                        if (sbId != null) {
                            daytonaClient.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), manifestPath, manifestContent)
                        }
                    }
                    if (sbId != null && nextWs.vmFileTree.isEmpty()) {
                        runCatching {
                            val (treePaths, _) = daytonaClient.listTree(
                                sandboxId = sbId,
                                apiKey = settings.daytonaApiKey,
                                apiUrl = settings.daytonaApiUrl,
                            )
                            if (treePaths.isNotEmpty()) {
                                nextWs = nextWs.copy(vmFileTree = treePaths, vmTotalFiles = treePaths.size)
                            }
                        }
                    } else if (manifestPath.isNotBlank() && manifestPath !in nextWs.vmFileTree) {
                        val updatedTree = (nextWs.vmFileTree + manifestPath).distinct().sorted()
                        nextWs = nextWs.copy(vmFileTree = updatedTree, vmTotalFiles = maxOf(updatedTree.size, nextWs.vmTotalFiles))
                    }
                    onWorkspaceUpdate(nextWs)
                    AgentToolResult(json.optBoolean("ok", false), json)
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", e.message ?: "Gagal install paket")
                            .put("summary", e.message?.take(80) ?: "Install paket gagal"),
                    )
                },
            )
        }

        "sandbox_git" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            }
            val action = args.optString("action", "status").trim().lowercase()
            val branch = args.optString("branch", "").trim()
            val create = args.optBoolean("create", false)
            val message = args.optString("message", "").trim()
            val requestedRemote = if (args.has("remote") && !args.isNull("remote")) args.optString("remote", "origin").trim().ifBlank { "origin" } else "origin"
            if (requestedRemote != "origin") {
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Remote '$requestedRemote' tidak diizinkan pada sandbox_git; hanya remote 'origin' yang didukung.")
                        .put("summary", "Remote tidak didukung"),
                )
            }
            val remote = "origin"
            val limit = args.optInt("limit", 10).coerceIn(1, 50)
            val paths = buildList {
                val arr = args.optJSONArray("paths")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            onStatus("Menjalankan git $action di Daytona VM…")
            val res = daytonaClient.runSandboxGit(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                action = action,
                branch = branch,
                create = create,
                message = message,
                paths = paths,
                remote = remote,
                limit = limit,
                githubToken = settings.githubToken,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            res.fold(
                onSuccess = { json ->
                    val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() } ?: ws.daytonaSandboxId
                    var nextWs = ws.copy(daytonaSandboxId = sbId)
                    if (json.optBoolean("ok", false) && action == "checkout" && sbId != null) {
                        var syncedCount = 0
                        daytonaClient.pullTreeAndFiles(
                            sandboxId = sbId,
                            maxFiles = 500,
                            apiKey = settings.daytonaApiKey,
                            apiUrl = settings.daytonaApiUrl,
                        ).onSuccess { (allPaths, pulledFiles) ->
                            nextWs = WorkspaceEngine.mergeWorkspaceFiles(
                                workspace = nextWs,
                                entries = pulledFiles,
                                clearDeletedPaths = true,
                                replaceProjectFiles = true,
                            ).copy(vmBacked = true, vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                            daytonaClient.markSyncedFiles(sbId, nextWs.projectId.orEmpty(), pulledFiles)
                            syncedCount = pulledFiles.size
                        }
                        json.put("syncedFromVm", syncedCount)
                    }
                    onWorkspaceUpdate(nextWs)
                    AgentToolResult(json.optBoolean("ok", false), json)
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", e.message ?: "Gagal menjalankan git $action")
                            .put("summary", e.message?.take(80) ?: "Git gagal"),
                    )
                },
            )
        }

        "sandbox_db_inspect" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            }
            val action = args.optString("action", "tables").trim().lowercase()
            val dbPath = args.optString("dbPath", "").trim()
            val sql = args.optString("sql", "").trim()
            val maxRows = args.optInt("maxRows", 50).coerceIn(1, 200)
            onStatus("Menginspeksi SQLite ($action) read-only di Daytona VM…")
            val res = daytonaClient.inspectSqliteDb(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                action = action,
                dbPath = dbPath,
                sql = sql,
                maxRows = maxRows,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            res.fold(
                onSuccess = { json ->
                    val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() }
                    if (sbId != null && ws.daytonaSandboxId != sbId) {
                        onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId))
                    }
                    AgentToolResult(json.optBoolean("ok", false), json)
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", e.message ?: "Gagal menginspeksi SQLite")
                            .put("summary", e.message?.take(80) ?: "DB inspect gagal"),
                    )
                },
            )
        }

        "sandbox_sync_vm" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            }
            val direction = args.optString("direction", "pull").trim().lowercase()
            val dir = args.optString("dir", "").trim()
            val force = args.optBoolean("force", false)
            val explicitPaths = buildList {
                val arr = args.optJSONArray("paths")
                if (arr != null) {
                    for (i in 0 until minOf(arr.length(), 30)) {
                        val norm = WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
                        if (norm.isNotBlank() && !norm.contains("..")) add(norm)
                    }
                }
            }.distinct()

            if (direction == "push") {
                onStatus("Menyinkronkan perubahan workspace ke Daytona VM…")
                if (explicitPaths.isNotEmpty()) {
                    val sbId = daytonaClient.ensureSandbox(
                        sandboxId = ws.daytonaSandboxId,
                        projectId = ws.projectId.orEmpty(),
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).getOrElse { e ->
                        return AgentToolResult(false, JSONObject().put("ok", false).put("error", e.message ?: "Sandbox error"))
                    }
                    val selectedFiles = explicitPaths.mapNotNull { p -> ws.files[p]?.let { p to it.content } }
                    val selectedDeletes = explicitPaths.filter { it in ws.deletedPaths && it !in ws.files }
                    val skippedMissing = explicitPaths.filter { it !in ws.files && it !in ws.deletedPaths }
                    if (selectedFiles.isEmpty() && selectedDeletes.isEmpty()) {
                        return AgentToolResult(
                            false,
                            JSONObject()
                                .put("ok", false)
                                .put("direction", "push")
                                .put("sandboxId", sbId)
                                .put("skippedMissingPaths", JSONArray(skippedMissing))
                                .put(
                                    "error",
                                    "Path tidak ditemukan di cache workspace lokal dan tidak ditandai hapus (tidak ada file VM yang dihapus): ${skippedMissing.joinToString(", ")}",
                                )
                                .put("summary", "Tidak ada file valid untuk di-push"),
                        )
                    }
                    daytonaClient.syncFiles(
                        sandboxId = sbId,
                        files = selectedFiles,
                        deletedPaths = selectedDeletes,
                        allowEmpty = selectedDeletes.isNotEmpty(),
                        projectId = ws.projectId.orEmpty(),
                        forceFull = force,
                        partialSync = true,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    val updatedTree = ((ws.vmFileTree - selectedDeletes.toSet()) + selectedFiles.map { it.first }).distinct().sorted()
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = sbId,
                            vmBacked = ws.vmBacked,
                            deletedPaths = ws.deletedPaths - selectedDeletes.toSet(),
                            vmFileTree = updatedTree,
                            vmTotalFiles = maxOf(updatedTree.size, ws.vmTotalFiles),
                        ),
                    )
                    val respJson = JSONObject()
                        .put("ok", true)
                        .put("direction", "push")
                        .put("sandboxId", sbId)
                        .put("pushedCount", selectedFiles.size)
                        .put("deletedCount", selectedDeletes.size)
                        .put("pulledCount", 0)
                        .put("summary", "Push ${selectedFiles.size} file ke VM selesai")
                    if (skippedMissing.isNotEmpty()) {
                        respJson.put("skippedMissingPaths", JSONArray(skippedMissing))
                        respJson.put("warning", "Path tidak ada di cache lokal dilewati tanpa menghapus file di VM: ${skippedMissing.joinToString(", ")}")
                    }
                    AgentToolResult(true, respJson)
                } else {
                    val (syncedWs, warn) = syncWorkspaceWriteThroughToVm(
                        ws = ws,
                        settings = settings,
                        onStatus = onStatus,
                        forceFull = force,
                    )
                    onWorkspaceUpdate(syncedWs)
                    AgentToolResult(
                        warn == null,
                        JSONObject()
                            .put("ok", warn == null)
                            .put("direction", "push")
                            .put("sandboxId", syncedWs.daytonaSandboxId.orEmpty())
                            .put("pushedCount", syncedWs.files.size)
                            .put("pulledCount", 0)
                            .put("summary", warn ?: "Push workspace (${syncedWs.files.size} file) ke VM selesai"),
                    )
                }
            } else if (direction == "pull") {
                val cleanDir = if (dir.isNotBlank()) {
                    sanitizeVmSubdir(dir)?.takeIf { it != "." } ?: if (dir == ".") "" else return AgentToolResult(
                        false,
                        JSONObject().put("ok", false).put("error", "Path dir tidak valid: '$dir'.").put("summary", "dir tidak valid"),
                    )
                } else {
                    ""
                }
                onStatus("Menarik file & tree terbaru dari Daytona VM…")
                val sbId = daytonaClient.ensureSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).getOrElse { e ->
                    return AgentToolResult(false, JSONObject().put("ok", false).put("error", e.message ?: "Sandbox error"))
                }
                var nextWs = ws.copy(daytonaSandboxId = sbId, vmBacked = true)
                var pulledCount = 0
                val pulledPathsList = mutableListOf<String>()
                val failedPathsList = mutableListOf<String>()

                if (explicitPaths.isNotEmpty()) {
                    var tb = daytonaClient.resolveToolboxBaseUrl(sbId, settings.daytonaApiKey, settings.daytonaApiUrl)
                    for (p in explicitPaths) {
                        val readRes = daytonaClient.readFile(
                            sandboxId = sbId,
                            toolboxBaseUrl = tb,
                            filePath = p,
                            apiKey = settings.daytonaApiKey,
                            apiUrl = settings.daytonaApiUrl,
                        )
                        readRes.onSuccess { (content, _) ->
                            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, p, content)
                            daytonaClient.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), p, content)
                            pulledCount += 1
                            pulledPathsList.add(p)
                        }.onFailure {
                            failedPathsList.add(p)
                        }
                    }
                    runCatching {
                        val (allTree, _) = daytonaClient.listTree(sbId, tb, dir = cleanDir, apiKey = settings.daytonaApiKey, apiUrl = settings.daytonaApiUrl)
                        if (allTree.isNotEmpty()) {
                            val mergedTree = (nextWs.vmFileTree + allTree + pulledPathsList).distinct().sorted()
                            nextWs = nextWs.copy(vmFileTree = mergedTree, vmTotalFiles = maxOf(mergedTree.size, nextWs.vmTotalFiles))
                        }
                    }
                } else {
                    val knownHashes = nextWs.files.entries.associate { (path, file) ->
                        WorkspaceEngine.normalizeWorkspacePath(path) to daytonaClient.contentSha256Hex(file.content)
                    }
                    val pullRes = daytonaClient.pullTreeAndFiles(
                        sandboxId = sbId,
                        maxFiles = 500,
                        knownFileHashes = knownHashes,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    pullRes.onFailure { e ->
                        return AgentToolResult(
                            false,
                            JSONObject().put("ok", false).put("error", e.message ?: "Gagal pull dari VM").put("summary", "Pull gagal"),
                        )
                    }
                    val (allPaths, pulledFiles) = pullRes.getOrThrow()
                    val filteredPulled = if (cleanDir.isNotBlank()) {
                        pulledFiles.filter { (p, _) -> p == cleanDir || p.startsWith("$cleanDir/") }
                    } else {
                        pulledFiles
                    }
                    nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                    for ((p, content) in filteredPulled) {
                        val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                        if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                            nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                            daytonaClient.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), clean, content)
                            pulledCount += 1
                            pulledPathsList.add(clean)
                        }
                    }
                }
                onWorkspaceUpdate(nextWs)
                val ok = explicitPaths.isEmpty() || pulledCount > 0 || failedPathsList.isEmpty()
                AgentToolResult(
                    ok,
                    JSONObject()
                        .put("ok", ok)
                        .put("direction", "pull")
                        .put("sandboxId", sbId)
                        .put("pulledCount", pulledCount)
                        .put("pulledPaths", JSONArray(pulledPathsList.take(40)))
                        .put("failedPaths", JSONArray(failedPathsList))
                        .put("totalVmFiles", nextWs.vmTotalFiles)
                        .put("summary", "Pull VM selesai (+$pulledCount file, ${nextWs.vmTotalFiles} total tree)"),
                )
            } else {
                AgentToolResult(
                    false,
                    JSONObject().put("ok", false).put("error", "Direction sandbox_sync_vm tidak valid: '$direction'. Gunakan 'pull' atau 'push'."),
                )
            }
        }

        "sandbox_render_remotion" -> {
            if (settings.daytonaApiKey.isBlank()) {
                return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
            }
            val compId = args.optString("compositionId", "MainVideo").ifBlank { "MainVideo" }
            val entryPoint = args.optString("entryPoint", "src/remotion/index.ts").ifBlank { "src/remotion/index.ts" }
            val outName = args.optString("outputFileName").takeIf { it.isNotBlank() }
            val renderType = args.optString("renderType", "video").ifBlank { "video" }
            val codec = args.optString("codec", if (renderType == "still") "png" else "h264").ifBlank { "h264" }
            val scale = if (args.has("scale") && !args.isNull("scale")) args.optDouble("scale", 1.0) else 1.0
            val muted = args.optBoolean("muted", false)
            val frameRange = args.optString("frameRange").takeIf { it.isNotBlank() }
            val propsObj = args.optJSONObject("props")
            val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)

            val renderRes = daytonaClient.renderRemotionVideoInSandbox(
                workspace = ws,
                compositionId = compId,
                entryPoint = entryPoint,
                outputFileName = outName,
                codec = codec,
                renderType = renderType,
                scale = scale,
                muted = muted,
                frameRange = frameRange,
                propsJson = propsObj,
                outputLocalDir = renderCacheDir,
                port = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
                onStatus = onStatus,
            )

            var persistedLocalPath: String? = renderRes.localFilePath
            var attachedToChat = false
            val sizeLabel = com.adamstudio.workspace.domain.StudioFormatUtils.formatBytes(renderRes.sizeBytes)
            val badge = if (renderRes.renderType == "still") "Remotion Still" else "Remotion ${renderRes.codec.uppercase()}"
            val metrics = "$compId • $sizeLabel"

            if (renderRes.ok) {
                val localPath = renderRes.localFilePath?.takeIf { it.isNotBlank() }
                if (localPath != null) {
                    val savedPath = onMediaFileGenerated?.invoke(
                        renderRes.mimeType,
                        localPath,
                        renderRes.fileName,
                        badge,
                        compId,
                        "remotion_render",
                        if (renderRes.renderType == "still") "Still" else "Render",
                        metrics,
                    )
                    if (!savedPath.isNullOrBlank()) {
                        persistedLocalPath = savedPath
                    }
                    attachedToChat = true
                } else if (!renderRes.base64Data.isNullOrBlank()) {
                    if (onScreenshotCapturedWithMeta != null) {
                        onScreenshotCapturedWithMeta(
                            renderRes.mimeType,
                            renderRes.base64Data,
                            renderRes.fileName,
                            badge,
                            compId,
                            "remotion_render",
                            null,
                            compId,
                            if (renderRes.renderType == "still") "Still" else "Render",
                            metrics,
                        )
                    } else {
                        onScreenshotCaptured(
                            renderRes.mimeType,
                            renderRes.base64Data,
                            renderRes.fileName,
                            badge,
                            compId,
                            "remotion_render",
                        )
                    }
                    attachedToChat = true
                }

                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = renderRes.sandboxId ?: ws.daytonaSandboxId,
                        vmBacked = true,
                        latestRemotionRender = com.adamstudio.workspace.data.model.RemotionRenderArtifact(
                            fileName = renderRes.fileName,
                            mimeType = renderRes.mimeType,
                            compositionId = renderRes.compositionId,
                            codec = renderRes.codec,
                            renderType = renderRes.renderType,
                            sizeBytes = renderRes.sizeBytes,
                            localFilePath = persistedLocalPath,
                            previewDownloadUrl = renderRes.previewDownloadUrl,
                        ),
                    ),
                )
            } else if (!renderRes.sandboxId.isNullOrBlank() && renderRes.sandboxId != ws.daytonaSandboxId) {
                onWorkspaceUpdate(ws.copy(daytonaSandboxId = renderRes.sandboxId, vmBacked = true))
            }

            val jsonOut = JSONObject()
                .put("ok", renderRes.ok)
                .put("sandboxId", renderRes.sandboxId.orEmpty())
                .put("compositionId", renderRes.compositionId)
                .put("renderType", renderRes.renderType)
                .put("codec", renderRes.codec)
                .put("scale", renderRes.scale)
                .put("muted", renderRes.muted)
                .put("mimeType", renderRes.mimeType)
                .put("fileName", renderRes.fileName)
                .put("outputPath", renderRes.outputPath)
                .put("publicRenderPath", renderRes.publicRenderPath)
                .put("sizeBytes", renderRes.sizeBytes)
                .put("attachedToChat", attachedToChat)
                .put("localFilePath", persistedLocalPath.orEmpty())
                .put("previewDownloadUrl", renderRes.previewDownloadUrl.orEmpty())
                .put("summary", renderRes.message ?: "Remotion render")
            if (!renderRes.downloadWarning.isNullOrBlank()) {
                jsonOut.put("downloadWarning", renderRes.downloadWarning)
            }
            if (!renderRes.output.isNullOrBlank()) {
                jsonOut.put("output", renderRes.output)
            }
            if (!renderRes.ok) {
                jsonOut.put("error", renderRes.message ?: "Render Remotion gagal")
            }
            val multimodalImages = buildList {
                val thB64 = renderRes.thumbnailBase64?.takeIf { it.isNotBlank() }
                if (thB64 != null) {
                    add(
                        AgentMultimodalImage(
                            mimeType = "image/jpeg",
                            base64Data = thB64,
                            caption = "Keyframe render Remotion (${renderRes.compositionId})",
                        ),
                    )
                }
            }
            AgentToolResult(renderRes.ok, jsonOut, multimodalImages = multimodalImages)
        }

        else -> null
    }
}

internal suspend fun GeminiEngine.runSandboxStartPreview(
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
    val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
    val mode = args.optString("mode", "dev").trim().lowercase().ifBlank { "dev" }
    val filesToDeploy = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
    return if (mode == "production") {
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
                ),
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
                ),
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

internal suspend fun GeminiEngine.runSandboxCheckProject(
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
    val checkType = args.optString("checkType", "all").trim().lowercase().ifBlank { "all" }
    val rawSubdir = args.optString("subdir", "").trim()
    val cleanSubdir = if (rawSubdir.isNotBlank()) {
        sanitizeVmSubdir(rawSubdir) ?: return AgentToolResult(
            false,
            JSONObject().put("ok", false).put("error", "Subdir tidak valid: '$rawSubdir'.").put("summary", "Subdir tidak valid"),
        )
    } else {
        null
    }
    val customCmd = args.optString("command").trim()
    onStatus("Menjalankan check ($checkType${cleanSubdir?.let { " • $it" }.orEmpty()}) di Daytona VM…")
    val sbId = daytonaClient.ensureSandbox(
        sandboxId = ws.daytonaSandboxId,
        projectId = ws.projectId.orEmpty(),
        apiKey = settings.daytonaApiKey,
        apiUrl = settings.daytonaApiUrl,
    ).getOrElse { e ->
        val msg = e.message ?: "Sandbox Daytona tidak tersedia"
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("checkType", checkType)
                .put("error", msg)
                .put("summary", msg.take(80)),
        )
    }
    val filesToSync = if (ws.files.isNotEmpty()) {
        WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
    } else {
        emptyList()
    }
    val tb = try {
        if (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty()) {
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
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message ?: "Gagal menyinkronkan file sebelum check ($checkType)"
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("checkType", checkType)
                .put("sandboxId", sbId)
                .put("error", msg)
                .put("summary", msg.take(80)),
        )
    }
    val nodeRoots = WorkspaceEngine.detectAllNodeRootDirs(ws.files, ws.vmFileTree)
    val pythonRoots = WorkspaceEngine.detectAllPythonRootDirs(ws.files, ws.vmFileTree)
    val checkCmd = buildPolyglotVmCheckCommand(
        nodeRoots = nodeRoots,
        pythonRoots = pythonRoots,
        checkType = checkType,
        subdirFilter = cleanSubdir,
        customCmd = customCmd,
        okMarker = "__ADAM_CHECK_OK__",
    )
    val exec = try {
        daytonaClient.execCommandResilient(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = checkCmd,
            cwd = "\$HOME/adam-app",
            timeoutSec = 180,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message ?: "Gagal menjalankan check ($checkType) di Daytona VM"
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("checkType", checkType)
                .put("sandboxId", sbId)
                .put("error", msg)
                .put("summary", msg.take(80)),
        )
    }
    val parsedDiagnostics = WorkspaceToolHelpers.parseProjectDiagnostics(exec.output)
    val bundleReport = WorkspaceToolHelpers.parseProductionBundleStats(exec.output)
    val passed = exec.exitCode == 0 && (customCmd.isNotBlank() || exec.output.contains("__ADAM_CHECK_OK__"))
    val nextBuildError = if (passed) {
        null
    } else {
        parsedDiagnostics.firstOrNull()?.let { "${it.file}:${it.line}: ${it.message}" }
            ?: exec.output.takeLast(400).ifBlank { "Check $checkType gagal (exit ${exec.exitCode})" }
    }
    val didSyncCheckFiles = filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty()
    val nextVmBacked = if (didSyncCheckFiles) true else ws.vmBacked
    val nextDeletedPaths = if (didSyncCheckFiles) emptyList() else ws.deletedPaths
    if (ws.vmBacked != nextVmBacked || ws.daytonaSandboxId != sbId || ws.lastBuildError != nextBuildError || ws.deletedPaths != nextDeletedPaths) {
        onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId, vmBacked = nextVmBacked, deletedPaths = nextDeletedPaths, lastBuildError = nextBuildError))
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
        .put("vmBuildRan", checkType in setOf("all", "build", ""))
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
    return AgentToolResult(passed, resultJson)
}

internal suspend fun GeminiEngine.runSandboxProcessControl(
    action: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    if (settings.daytonaApiKey.isBlank()) {
        return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
    }
    val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
    onStatus("Kontrol proses server ($action, port $port) di Daytona VM…")
    val sbId = daytonaClient.ensureSandbox(
        sandboxId = ws.daytonaSandboxId,
        projectId = ws.projectId.orEmpty(),
        apiKey = settings.daytonaApiKey,
        apiUrl = settings.daytonaApiUrl,
    ).getOrElse { e ->
        return AgentToolResult(
            false,
            JSONObject().put("ok", false).put("error", e.message ?: "Sandbox tidak tersedia").put("summary", "Sandbox error"),
        )
    }
    return when (action) {
        "status" -> {
            val telemetry = daytonaClient.inspectVmTelemetry(
                sandboxId = sbId,
                targetPort = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).getOrElse { e ->
                return AgentToolResult(
                    false,
                    JSONObject().put("ok", false).put("error", e.message ?: "Telemetry gagal").put("summary", "Status gagal"),
                )
            }
            val serverAlive = telemetry.devServerRunning || telemetry.hostingSupervisorAlive || port in telemetry.listeningPorts
            val previewPair = if (serverAlive) {
                runCatching {
                    daytonaClient.getPreviewUrl(
                        sandboxId = sbId,
                        port = port,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                }.getOrNull()
            } else {
                null
            }
            val resolvedPreviewUrl = previewPair?.first?.takeIf { it.isNotBlank() }
            val resolvedPreviewToken = previewPair?.second
            val previewChanged = resolvedPreviewUrl != null &&
                (resolvedPreviewUrl != ws.daytonaPreviewUrl || resolvedPreviewToken != ws.daytonaPreviewToken || ws.selectedPort != port)
            val resolvedHostingMode = telemetry.hostingMode?.takeIf { it.isNotBlank() }
                ?: if (serverAlive) ws.hostingMode.ifBlank { "dev" } else ws.hostingMode
            val resolvedTunnelUrl = telemetry.hostingTunnelUrl ?: ws.hostingTunnelUrl
            if (ws.daytonaSandboxId != sbId ||
                previewChanged ||
                resolvedHostingMode != ws.hostingMode ||
                resolvedTunnelUrl != ws.hostingTunnelUrl
            ) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = sbId,
                        daytonaPreviewUrl = resolvedPreviewUrl ?: ws.daytonaPreviewUrl,
                        daytonaPreviewToken = if (resolvedPreviewUrl != null) resolvedPreviewToken else ws.daytonaPreviewToken,
                        selectedPort = if (resolvedPreviewUrl != null) port else ws.selectedPort,
                        deployNonce = if (previewChanged) ws.deployNonce + 1 else ws.deployNonce,
                        vmBacked = if (serverAlive) true else ws.vmBacked,
                        hostingMode = resolvedHostingMode,
                        hostingTunnelUrl = resolvedTunnelUrl,
                    ),
                )
            }
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("sandboxId", sbId)
                    .put("port", port)
                    .apply {
                        val effectiveUrl = resolvedPreviewUrl ?: ws.daytonaPreviewUrl
                        if (!effectiveUrl.isNullOrBlank()) {
                            put("previewUrl", effectiveUrl)
                        }
                    }
                    .put("devServerRunning", telemetry.devServerRunning)
                    .put("devServerPid", telemetry.devServerPid ?: "")
                    .put("listeningPorts", JSONArray(telemetry.listeningPorts))
                    .put("hostingMode", resolvedHostingMode)
                    .put("hostingSupervisorAlive", telemetry.hostingSupervisorAlive)
                    .put("hostingRestartCount", telemetry.hostingRestartCount)
                    .put("hostingTunnelUrl", telemetry.hostingTunnelUrl ?: "")
                    .put("memoryUsedMb", telemetry.memoryUsedMb)
                    .put("memoryTotalMb", telemetry.memoryTotalMb)
                    .put("diskUsedPct", telemetry.diskUsedPct)
                    .put(
                        "summary",
                        "Server ${if (serverAlive) "aktif" else "mati"} • port=${telemetry.listeningPorts.joinToString(",")}",
                    ),
            )
        }

        "stop" -> {
            val status = daytonaClient.stopHostingService(
                sandboxId = sbId,
                port = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = sbId,
                    vmBacked = ws.vmBacked,
                    hostingMode = "stopped",
                    hostingTunnelUrl = null,
                ),
            )
            AgentToolResult(
                status.ok,
                JSONObject()
                    .put("ok", status.ok)
                    .put("sandboxId", sbId)
                    .put("mode", status.mode)
                    .put("port", port)
                    .put("supervisorAlive", status.supervisorAlive)
                    .put("summary", status.message ?: "Service dihentikan"),
            )
        }

        "restart" -> {
            val restarted = daytonaClient.restartHostingService(
                sandboxId = sbId,
                port = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (restarted.ok) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = sbId,
                        daytonaPreviewUrl = restarted.hostingUrl ?: ws.daytonaPreviewUrl,
                        daytonaPreviewToken = restarted.previewToken ?: ws.daytonaPreviewToken,
                        selectedPort = port,
                        deployNonce = ws.deployNonce + 1,
                        vmBacked = ws.vmBacked,
                        hostingMode = restarted.mode,
                        hostingTunnelUrl = restarted.tunnelUrl ?: ws.hostingTunnelUrl,
                    ),
                )
                AgentToolResult(
                    true,
                    JSONObject()
                        .put("ok", true)
                        .put("sandboxId", sbId)
                        .put("mode", restarted.mode)
                        .put("port", port)
                        .put("previewUrl", restarted.hostingUrl)
                        .put("tunnelUrl", restarted.tunnelUrl)
                        .put("supervisorAlive", restarted.supervisorAlive)
                        .put("summary", restarted.message ?: "Production Host direstart"),
                )
            } else {
                val filesToDeploy = if (ws.files.isNotEmpty()) {
                    WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
                } else {
                    emptyList()
                }
                val dep = daytonaClient.deployAndPreview(
                    sandboxId = sbId,
                    projectId = ws.projectId.orEmpty(),
                    files = filesToDeploy,
                    deletedPaths = ws.deletedPaths,
                    port = port,
                    preferBundle = false,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (dep.ok && !dep.previewUrl.isNullOrBlank()) {
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = dep.sandboxId ?: sbId,
                            daytonaPreviewUrl = dep.previewUrl,
                            daytonaPreviewToken = dep.previewToken,
                            selectedPort = port,
                            deployNonce = ws.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                            hostingMode = "dev",
                        ),
                    )
                }
                AgentToolResult(
                    dep.ok,
                    JSONObject()
                        .put("ok", dep.ok)
                        .put("sandboxId", dep.sandboxId ?: sbId)
                        .put("mode", "dev")
                        .put("port", port)
                        .put("previewUrl", dep.previewUrl)
                        .put("output", dep.output?.takeLast(2500))
                        .put("summary", dep.message ?: "Dev server direstart di :$port"),
                )
            }
        }

        "tunnel" -> {
            val tunnelRes = daytonaClient.startQuickTunnelDetailed(
                sandboxId = sbId,
                port = port,
                tunnelToken = settings.cloudflareTunnelToken.takeIf { it.isNotBlank() },
                customPublicUrl = settings.cloudflareTunnelUrl.takeIf { it.isNotBlank() },
                allowFallbackTunnel = settings.cloudflareTunnelFallback,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            tunnelRes.fold(
                onSuccess = { result ->
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = sbId,
                            vmBacked = ws.vmBacked,
                            hostingTunnelUrl = result.url,
                            hostingTunnelProvider = result.provider,
                        ),
                    )
                    AgentToolResult(
                        true,
                        JSONObject()
                            .put("ok", true)
                            .put("sandboxId", sbId)
                            .put("port", port)
                            .put("tunnelUrl", result.url)
                            .put("provider", result.provider)
                            .put("summary", "Tunnel (${result.provider}) aktif: ${result.url}"),
                    )
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("sandboxId", sbId)
                            .put("error", e.message ?: "Gagal membuka tunnel")
                            .put("summary", "Tunnel gagal"),
                    )
                },
            )
        }

        "stop_tunnel" -> {
            val stopRes = daytonaClient.stopQuickTunnel(
                sandboxId = sbId,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = sbId,
                    vmBacked = ws.vmBacked,
                    hostingTunnelUrl = null,
                    hostingTunnelProvider = null,
                ),
            )
            stopRes.fold(
                onSuccess = {
                    AgentToolResult(
                        true,
                        JSONObject()
                            .put("ok", true)
                            .put("sandboxId", sbId)
                            .put("summary", "Tunnel dihentikan"),
                    )
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("sandboxId", sbId)
                            .put("error", e.message ?: "Gagal menghentikan tunnel")
                            .put("summary", "Stop tunnel gagal"),
                    )
                },
            )
        }

        else -> AgentToolResult(
            false,
            JSONObject().put("ok", false).put("error", "Action tidak dikenal: '$action'.").put("summary", "Action tidak valid"),
        )
    }
}
