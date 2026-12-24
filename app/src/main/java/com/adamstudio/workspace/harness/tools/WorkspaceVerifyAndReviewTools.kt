package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.domain.HarnessSpecAuditGuard
import com.adamstudio.workspace.domain.ReanimateEditorialGuard
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.automation.buildPolyglotVmCheckCommand
import com.adamstudio.workspace.harness.automation.toCompactSummary
import com.adamstudio.workspace.harness.automation.toJson
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import org.json.JSONArray
import org.json.JSONObject

internal object WorkspaceVerifyProjectTool : HarnessTool {
    override val name: String = "workspace_verify_project"
    override val aliases: Set<String> = setOf("workspace_self_review")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "workspace_verify_project",
        "Verifikasi proyek & Self-Review terpadu: `checkType='all'` (default: validasi statis + `tsc`/ESLint/`npm run build`/Python `compileall` di VM + audit bundle + `selfReview` skor 0-100 kelengkapan kontrak/dependensi/orphan); atau `'static'` (audit self-review cepat), `'typecheck'`, `'lint'`, `'build'`, `'test'` (`npm test`/`pytest`).",
        """{"type":"OBJECT","properties":{"checkType":{"type":"STRING","enum":["all","static","typecheck","lint","build","test"],"description":"Default 'all'. Gunakan 'test' untuk menjalankan suite unit/integrasi, 'static' untuk audit kontrak & orphan cepat."},"subdir":{"type":"STRING","description":"Opsional: batasi cek pada subfolder (mis. 'frontend' atau 'backend')."},"command":{"type":"STRING","description":"Opsional: command check custom di VM."}},"required":[]}""",
    )

    override fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean =
        toolName == "workspace_self_review" || args.optString("checkType").trim().lowercase() == "static"

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean = isCacheableReadOnly(toolName, args)
    override fun isParallelizable(toolName: String, args: JSONObject): Boolean = isCacheableReadOnly(toolName, args)

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean =
        toolName == "workspace_verify_project" && args.optString("checkType", "all").trim().lowercase() != "static"

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        if (toolName == "workspace_self_review") return "kontrak & dep audit"
        val ct = args.optString("checkType", "all").ifBlank { "all" }
        val sub = args.optString("subdir").trim()
        return if (sub.isNotBlank()) "$ct ($sub)" else ct
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val settings = ctx.settings
        val forbidGradients = WorkspaceToolHelpers.isGradientForbiddenByUser(ctx.latestUserPrompt)
        val allowMultiStopGradients = !forbidGradients &&
            WorkspaceToolHelpers.isGradientRequestedByUser(ctx.latestUserPrompt)
        val allowGradients = !forbidGradients || allowMultiStopGradients

        if (toolName == "workspace_self_review") {
            val report = WorkspaceSelfReviewEngine.analyze(
                ws = ws,
                vmBuildPassed = ctx.vmBuildPassed,
                allowGradients = allowGradients,
                forbidGradients = forbidGradients,
            )
            val json = report.toJson()
            if (ctx.builderMode == BuilderMode.REANIMATE && ws.files.keys.any { it == "src/remotion/edl.ts" || it.endsWith("/src/remotion/edl.ts") }) {
                json.put("editorialAudit", ReanimateEditorialGuard.auditWorkspace(ws.files).toJson())
            }
            var finalOk = report.ok
            if (ctx.builderMode == BuilderMode.HARNESS_BUILDER) {
                val harnessAudit = HarnessSpecAuditGuard.auditWorkspace(ws.files, ws.vmFileTree, ctx.latestUserPrompt)
                json.put("harnessAudit", harnessAudit.toJson())
                json.put("hasHarnessAuditBlockers", !harnessAudit.ok)
                json.put("harnessAuditBlockers", JSONArray(harnessAudit.blockingIssues.take(8)))
                finalOk = finalOk && harnessAudit.ok
            }
            return AgentToolResult(finalOk, json)
        }

        val checkType = args.optString("checkType", "all").trim().lowercase().ifBlank { "all" }
        val rawSubdir = args.optString("subdir", "").trim()
        val customCmd = args.optString("command", "").trim()
        if (checkType == "static") {
            val report = WorkspaceSelfReviewEngine.analyze(
                ws = ws,
                vmBuildPassed = ctx.vmBuildPassed,
                allowGradients = allowGradients,
                forbidGradients = forbidGradients,
            )
            val json = report.toJson()
            if (ctx.builderMode == BuilderMode.REANIMATE && ws.files.keys.any { it == "src/remotion/edl.ts" || it.endsWith("/src/remotion/edl.ts") }) {
                json.put("editorialAudit", ReanimateEditorialGuard.auditWorkspace(ws.files).toJson())
            }
            var finalOk = report.ok
            if (ctx.builderMode == BuilderMode.HARNESS_BUILDER) {
                val harnessAudit = HarnessSpecAuditGuard.auditWorkspace(ws.files, ws.vmFileTree, ctx.latestUserPrompt)
                json.put("harnessAudit", harnessAudit.toJson())
                json.put("hasHarnessAuditBlockers", !harnessAudit.ok)
                json.put("harnessAuditBlockers", JSONArray(harnessAudit.blockingIssues.take(8)))
                finalOk = finalOk && harnessAudit.ok
            }
            return AgentToolResult(finalOk, json)
        }
        if (checkType in setOf("typecheck", "lint", "build", "test") || rawSubdir.isNotBlank() || customCmd.isNotBlank()) {
            var latestWs = ws
            val checkRes = runSandboxCheckProjectImpl(
                runtime = ctx.runtime,
                args = args,
                ws = ws,
                settings = settings,
                onWorkspaceUpdate = { next ->
                    latestWs = next
                    ctx.onWorkspaceUpdate(next)
                },
                onStatus = ctx.onStatus,
            )
            if (checkType == "all" && checkRes.json.has("exitCode")) {
                val selfReview = WorkspaceSelfReviewEngine.analyze(
                    ws = latestWs,
                    vmBuildPassed = checkRes.ok,
                    allowGradients = allowGradients,
                    forbidGradients = forbidGradients,
                )
                checkRes.json.put("selfReview", selfReview.toJson())
            }
            var finalOk = checkRes.ok
            if (ctx.builderMode == BuilderMode.HARNESS_BUILDER) {
                val harnessAudit = HarnessSpecAuditGuard.auditWorkspace(
                    files = latestWs.files,
                    vmFileTree = latestWs.vmFileTree,
                    userPrompt = ctx.latestUserPrompt,
                )
                checkRes.json.put("harnessAudit", harnessAudit.toJson())
                checkRes.json.put("hasHarnessAuditBlockers", !harnessAudit.ok)
                checkRes.json.put("harnessAuditBlockers", JSONArray(harnessAudit.blockingIssues.take(8)))
                if (checkType == "test") {
                    checkRes.json.put("testPassed", checkRes.ok)
                }
                if (!harnessAudit.ok) {
                    val issuesArr = checkRes.json.optJSONArray("issues") ?: JSONArray().also { checkRes.json.put("issues", it) }
                    harnessAudit.blockingIssues.forEach { msg -> issuesArr.put("[harnessAudit] $msg") }
                    val existingSummary = checkRes.json.optString("summary").ifBlank { "Check $checkType selesai" }
                    checkRes.json.put(
                        "summary",
                        "$existingSummary | harnessAudit menemukan ${harnessAudit.blockingIssues.size} blocker",
                    )
                    finalOk = false
                    checkRes.json.put("ok", false)
                }
            }
            return AgentToolResult(finalOk, checkRes.json)
        }
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "DAYTONA_API_KEY wajib diisi di Settings > Koneksi untuk verifikasi workspace di Daytona VM.")
                    .put("summary", "DAYTONA_API_KEY belum diisi"),
            )
        }
        var workingWs = ws
        val (staticOk, reportMap) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = workingWs.files,
            extraKnownPaths = workingWs.vmFileTree,
            allowGradients = allowGradients,
            forbidGradients = forbidGradients,
            strictSolidRemotion = ctx.builderMode == BuilderMode.REANIMATE && !allowMultiStopGradients,
        )
        val reportJson = JSONObject(reportMap)
        val rawStaticIssues = mutableListOf<String>()
        reportJson.optJSONArray("issues")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { rawStaticIssues.add(it) }
        }
        val softVmImportOrPkgIssues = mutableListOf<String>()
        val hardStaticBlockers = mutableListOf<String>()
        rawStaticIssues.forEach { msg ->
            val isSoftImportMiss = msg.contains("yang tidak ada di workspace.", ignoreCase = true)
            if (isSoftImportMiss) {
                softVmImportOrPkgIssues.add(msg)
            } else {
                hardStaticBlockers.add(msg)
            }
        }
        var warningCount = reportJson.optJSONArray("warnings")?.length() ?: 0

        var buildCheckPassed = true
        var vmBuildRan = false
        var vmBuildOutput = ""
        var bundleReport = WorkspaceToolHelpers.ProductionBundleReport()
        val nodeRoots = WorkspaceEngine.detectAllNodeRootDirs(workingWs.files, workingWs.vmFileTree)
        val pythonRoots = WorkspaceEngine.detectAllPythonRootDirs(workingWs.files, workingWs.vmFileTree)
        val hasPkgOrReq = nodeRoots.isNotEmpty() || pythonRoots.isNotEmpty()
        if (hardStaticBlockers.isEmpty() && hasPkgOrReq) {
            vmBuildRan = true
            ctx.onStatus("Menjalankan verifikasi poliglot typecheck, lint & build di Daytona VM…")
            val runBuildRes = runCatching {
                val sbId = ctx.runtime.daytonaClient.ensureSandbox(workingWs.daytonaSandboxId, workingWs.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
                val filesToSync = WorkspaceEngine.scaffoldRunnableProjectFiles(workingWs.files, workingWs.plan?.title, port = workingWs.selectedPort)
                val tb = ctx.runtime.daytonaClient.syncFiles(
                    sandboxId = sbId,
                    files = filesToSync,
                    deletedPaths = workingWs.deletedPaths,
                    allowEmpty = workingWs.deletedPaths.isNotEmpty(),
                    projectId = workingWs.projectId.orEmpty(),
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                val verifyCmd = buildPolyglotVmCheckCommand(
                    nodeRoots = nodeRoots,
                    pythonRoots = pythonRoots,
                    checkType = "all",
                    okMarker = "__ADAM_VERIFY_BUILD_OK__",
                )
                val exec = ctx.runtime.daytonaClient.execCommandResilient(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    command = verifyCmd,
                    cwd = "\$HOME/adam-app",
                    timeoutSec = 240,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (!workingWs.vmBacked || workingWs.daytonaSandboxId != sbId || workingWs.deletedPaths.isNotEmpty()) {
                    workingWs = workingWs.copy(daytonaSandboxId = sbId, vmBacked = true, deletedPaths = emptyList())
                }
                exec
            }
            runBuildRes.onSuccess { exec ->
                vmBuildOutput = exec.output.takeLast(3500)
                bundleReport = WorkspaceToolHelpers.parseProductionBundleStats(exec.output)
                if (bundleReport.available) {
                    reportJson.put("bundleStats", bundleReport.toJson())
                    val bundleSummary = bundleReport.toCompactSummary()
                    if (bundleSummary.isNotBlank()) {
                        reportJson.put("bundleStatsSummary", bundleSummary)
                    }
                    if (bundleReport.warnings.isNotEmpty()) {
                        val warnArr = reportJson.optJSONArray("warnings") ?: JSONArray().also { reportJson.put("warnings", it) }
                        bundleReport.warnings.forEach { warnArr.put(it) }
                        warningCount = warnArr.length()
                    }
                }
                val diags = WorkspaceToolHelpers.parseProjectDiagnostics(exec.output)
                if (diags.isNotEmpty()) {
                    val dArr = JSONArray().apply {
                        diags.forEach { d ->
                            put(
                                JSONObject()
                                    .put("file", d.file)
                                    .put("line", d.line)
                                    .put("column", d.column)
                                    .put("code", d.code ?: "")
                                    .put("severity", d.severity)
                                    .put("message", d.message),
                            )
                        }
                    }
                    reportJson.put("diagnostics", dArr)
                }
                if (exec.exitCode != 0 || !exec.output.contains("__ADAM_VERIFY_BUILD_OK__")) {
                    buildCheckPassed = false
                    val label = if (exec.exitCode == 4) "ESLint" else "tsc/build"
                    hardStaticBlockers.add("Daytona VM $label gagal (exit ${exec.exitCode}): ${vmBuildOutput.takeLast(500)}")
                }
            }.onFailure { err ->
                buildCheckPassed = false
                hardStaticBlockers.add("Gagal menjalankan verifikasi build di Daytona VM: ${err.message ?: "error"}")
            }
        }

        val combinedIssues = mutableListOf<String>().apply { addAll(hardStaticBlockers) }
        if (softVmImportOrPkgIssues.isNotEmpty()) {
            if (vmBuildRan && buildCheckPassed) {
                val warnArr = reportJson.optJSONArray("warnings") ?: JSONArray().also { reportJson.put("warnings", it) }
                softVmImportOrPkgIssues.forEach { msg ->
                    warnArr.put("$msg (terverifikasi lolos compiler VM)")
                }
                warningCount = warnArr.length()
            } else {
                combinedIssues.addAll(softVmImportOrPkgIssues)
            }
        }

        val harnessAudit = if (ctx.builderMode == BuilderMode.HARNESS_BUILDER) {
            HarnessSpecAuditGuard.auditWorkspace(
                files = workingWs.files,
                vmFileTree = workingWs.vmFileTree,
                userPrompt = ctx.latestUserPrompt,
            )
        } else {
            null
        }
        if (harnessAudit != null) {
            reportJson.put("harnessAudit", harnessAudit.toJson())
            reportJson.put("hasHarnessAuditBlockers", !harnessAudit.ok)
            reportJson.put("harnessAuditBlockers", JSONArray(harnessAudit.blockingIssues.take(8)))
            if (!harnessAudit.ok) {
                harnessAudit.blockingIssues.forEach { msg ->
                    combinedIssues.add("[harnessAudit] $msg")
                }
            }
        }

        val finalOk = combinedIssues.isEmpty() && buildCheckPassed && (harnessAudit?.ok != false)
        reportJson.put("ok", finalOk)
        reportJson.put("vmBuildRan", vmBuildRan)
        reportJson.put("issues", JSONArray(combinedIssues))
        reportJson.put("nodeRootsChecked", JSONArray(nodeRoots))
        reportJson.put("pythonRootsChecked", JSONArray(pythonRoots))
        if (vmBuildOutput.isNotBlank()) {
            reportJson.put("vmBuildOutput", vmBuildOutput)
        }

        val selfReview = WorkspaceSelfReviewEngine.analyze(
            ws = workingWs,
            vmBuildPassed = vmBuildRan && buildCheckPassed,
            allowGradients = allowGradients,
            forbidGradients = forbidGradients,
            precomputedStaticVerify = staticOk to reportMap,
        )
        val fullyVerified = finalOk && selfReview.ok
        val nextBuildError = if (finalOk) null else combinedIssues.firstOrNull()?.take(450)
        workingWs = workingWs.copy(lastBuildError = nextBuildError)
        workingWs.plan?.let { curPlan ->
            val updatedTasks = if (fullyVerified) {
                curPlan.tasks.map { t -> if (t.status == "in_progress") t.copy(status = "completed") else t }
            } else {
                curPlan.tasks
            }
            val nextStatus = when {
                fullyVerified && updatedTasks.all { it.status == "completed" } -> "ready"
                else -> "verifying"
            }
            val nextPlan = curPlan.copy(
                tasks = updatedTasks,
                status = nextStatus,
                updatedAt = System.currentTimeMillis(),
            )
            ctx.onPlan(nextPlan)
            workingWs = WorkspaceEngine.updateWorkspacePlan(workingWs, nextPlan)
        }
        if (workingWs != ws) {
            ctx.onWorkspaceUpdate(workingWs)
        }
        val selfReviewBlockers = selfReview.blockers.take(8)
        reportJson.put("selfReview", selfReview.toJson())
        reportJson.put("hasSelfReviewBlockers", !selfReview.ok)
        reportJson.put("selfReviewBlockers", JSONArray(selfReviewBlockers))
        if (ctx.builderMode == BuilderMode.REANIMATE &&
            workingWs.files.keys.any { it == "src/remotion/edl.ts" || it.endsWith("/src/remotion/edl.ts") }
        ) {
            val editorialAudit = ReanimateEditorialGuard.auditWorkspace(workingWs.files)
            reportJson.put("editorialAudit", editorialAudit.toJson())
        }
        if (fullyVerified) {
            ctx.checkpointStore?.saveCheckpoint("verified-green", workingWs, autoCreated = true)
        }
        val warnSuffix = if (warningCount > 0) " ($warningCount catatan kualitas)" else ""
        val bundleSuffix = bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        val summary = if (finalOk) {
            if (!selfReview.ok) {
                val baseLabel = if (vmBuildRan) "Build VM lolos" else "Verifikasi statis lolos"
                val blockerPreview = selfReviewBlockers.take(2).joinToString("; ")
                "$baseLabel, namun self-review menemukan ${selfReview.blockers.size} blocker: $blockerPreview$warnSuffix$bundleSuffix"
            } else if (vmBuildRan) {
                "Verifikasi statis & build VM lolos$warnSuffix$bundleSuffix"
            } else {
                "Verifikasi statis lolos$warnSuffix"
            }
        } else {
            "Verifikasi menemukan ${combinedIssues.size} masalah"
        }
        return AgentToolResult(finalOk, reportJson.put("summary", summary))
    }
}
