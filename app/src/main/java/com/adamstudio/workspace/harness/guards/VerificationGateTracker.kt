package com.adamstudio.workspace.harness.guards

import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.PersistedVisualBaseline
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.isReadOnlySandboxCommand
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.DEFAULT_MUTATING_TOOLS
import org.json.JSONArray
import org.json.JSONObject

internal fun isWorkspaceSnapshotRollback(args: JSONObject): Boolean {
    val act = if (args.has("action") && !args.isNull("action")) args.optString("action").trim().lowercase() else ""
    if (act == "rollback") return true
    if (act.isNotEmpty()) return false
    val hasCpId = args.has("checkpointId") && !args.isNull("checkpointId") && args.optString("checkpointId").isNotBlank()
    val hasTarget = args.has("target") && !args.isNull("target") && args.optString("target").isNotBlank()
    return hasCpId || hasTarget
}

internal fun isActionAwareMutatingToolCall(
    toolName: String,
    args: JSONObject,
    mutatingTools: Set<String> = DEFAULT_MUTATING_TOOLS,
): Boolean {
    if (toolName == "sandbox_run_command") {
        val cmd = args.optString("command", "")
        return cmd.isNotBlank() && !isReadOnlySandboxCommand(cmd)
    }
    if (toolName in mutatingTools) return true
    return when (toolName) {
        "workspace_snapshot" -> isWorkspaceSnapshotRollback(args)
        "sandbox_sync_vm" -> args.optString("direction", "pull").trim().lowercase() == "pull"
        "sandbox_env" -> args.optString("action", "list").trim().lowercase() in setOf("set", "unset")
        "sandbox_git" -> args.optString("action", "status").trim().lowercase() == "checkout"
        "sandbox_video_clipper" -> {
            val act = args.optString("action", "").trim().lowercase()
            act in setOf("upload_attachment", "cut_clip") ||
                (act == "transcribe" && args.optBoolean("writeCaptionsTs", false))
        }
        else -> false
    }
}

internal fun updateVerifiedStateAfterTool(
    currentVerified: Boolean,
    toolName: String,
    args: JSONObject,
    ok: Boolean,
    mutatingTools: Set<String> = DEFAULT_MUTATING_TOOLS,
): Boolean {
    if (ok && isActionAwareMutatingToolCall(toolName, args, mutatingTools)) {
        return false
    }
    return when (toolName) {
        "workspace_verify_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase()
            when {
                checkType == "static" -> currentVerified
                !ok -> false
                checkType in setOf("all", "build", "") -> true
                else -> currentVerified
            }
        }
        "sandbox_e2e_verify" -> if (!ok) false else currentVerified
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

internal data class VisualCaptureIssueSnapshot(
    val wcagContrastIssueCount: Int = 0,
    val clippedElementCount: Int = 0,
    val placeholderTextCount: Int = 0,
    val unloadedFontCount: Int = 0,
    val deadControlCount: Int = 0,
    val emptySvgCount: Int = 0,
    val rawHtmlControlCount: Int = 0,
    val missingCustomScrollbarCount: Int = 0,
    val distortedImageCount: Int = 0,
    val smallTapTargetCount: Int = 0,
    val overlapIssueCount: Int = 0,
    val gradientCount: Int = 0,
    val garishGradientCount: Int = 0,
    val stuckHiddenCount: Int = 0,
    val captureCount: Int = 1,
)

internal class BehavioralVerificationTracker(
    private val allowGradients: Boolean = true,
    private val allowMultiStopGradients: Boolean = false,
    private val isReanimateMode: Boolean = false,
) {
    var wroteFilesInRun: Boolean = false
        private set
    var wroteUiFilesInRun: Boolean = false
        private set
    var minorNonLayoutUiOnlyInRun: Boolean = false
        private set
    var wroteInteractiveCodeInRun: Boolean = false
        private set
    var staticOrBuildVerified: Boolean = false
        private set
    var vmBuildPassedInRun: Boolean = false
        private set
    var selfReviewRunInRun: Boolean = false
        private set
    var hasSelfReviewBlockers: Boolean = false
        private set
    var testPassedInRun: Boolean = false
        private set
    var e2eFailedInRun: Boolean = false
        private set
    var e2ePassedInRun: Boolean = false
        private set
    var browserQaPassedInRun: Boolean = false
        private set
    var screenshotCapturedInRun: Boolean = false
        private set
    var visualIssuesPendingInRun: Boolean = false
        private set
    var hasCriticalVisualBlockerInRun: Boolean = false
        private set
    var customUiWriteBatchCount: Int = 0
        private set
    var touchedRemotionInRun: Boolean = false
        private set
    var remotionRenderedInRun: Boolean = false
        private set
    var clipperCutInRun: Boolean = false
        private set
    var remotionRenderedVideoInRun: Boolean = false
        private set

    private var beforeVisualBaseline: VisualCaptureIssueSnapshot? = null
    private var requiresMandatoryVisualScreenshot: Boolean = false
    private val touchedUiPathsInRun = LinkedHashSet<String>()
    private val _softVisualPolishNotesInRun = mutableListOf<String>()
    val softVisualPolishNotesInRun: List<String> get() = _softVisualPolishNotesInRun.toList()
    private val _advisoryVisualNotesInRun = mutableListOf<String>()
    val advisoryVisualNotesInRun: List<String> get() = _advisoryVisualNotesInRun.toList()
    val touchedNonRemotionWebUiInRun: Boolean get() = wroteUiFilesInRun

    fun hydrateFromJournal(journal: PersistedAgentRunJournal) {
        wroteFilesInRun = journal.wroteFilesInRun
        wroteUiFilesInRun = journal.wroteUiFilesInRun
        minorNonLayoutUiOnlyInRun = journal.minorNonLayoutUiOnlyInRun
        wroteInteractiveCodeInRun = journal.wroteInteractiveCodeInRun
        staticOrBuildVerified = journal.staticOrBuildVerified
        vmBuildPassedInRun = journal.vmBuildPassedInRun
        selfReviewRunInRun = journal.selfReviewRunInRun
        hasSelfReviewBlockers = journal.hasSelfReviewBlockers
        testPassedInRun = journal.testPassedInRun
        e2eFailedInRun = journal.e2eFailedInRun
        e2ePassedInRun = journal.e2ePassedInRun
        browserQaPassedInRun = journal.browserQaPassedInRun
        screenshotCapturedInRun = journal.screenshotCapturedInRun
        visualIssuesPendingInRun = journal.visualIssuesPendingInRun
        hasCriticalVisualBlockerInRun = journal.hasCriticalVisualBlockerInRun
        customUiWriteBatchCount = journal.customUiWriteBatchCount
        requiresMandatoryVisualScreenshot = journal.requiresMandatoryVisualScreenshot
        touchedRemotionInRun = journal.touchedRemotionInRun
        remotionRenderedInRun = journal.remotionRenderedInRun
        clipperCutInRun = journal.clipperCutInRun
        remotionRenderedVideoInRun = journal.remotionRenderedVideoInRun
        touchedUiPathsInRun.clear()
        touchedUiPathsInRun.addAll(journal.touchedUiPathsInRun.take(64))
        _softVisualPolishNotesInRun.clear()
        _softVisualPolishNotesInRun.addAll(journal.softVisualPolishNotesInRun.take(24))
        beforeVisualBaseline = journal.beforeVisualBaseline?.let { b ->
            VisualCaptureIssueSnapshot(
                wcagContrastIssueCount = b.wcagContrastIssueCount,
                clippedElementCount = b.clippedElementCount,
                placeholderTextCount = b.placeholderTextCount,
                unloadedFontCount = b.unloadedFontCount,
                deadControlCount = b.deadControlCount,
                emptySvgCount = b.emptySvgCount,
                rawHtmlControlCount = b.rawHtmlControlCount,
                missingCustomScrollbarCount = b.missingCustomScrollbarCount,
                distortedImageCount = b.distortedImageCount,
                smallTapTargetCount = b.smallTapTargetCount,
                overlapIssueCount = b.overlapIssueCount,
                gradientCount = b.gradientCount,
                garishGradientCount = b.garishGradientCount,
                stuckHiddenCount = b.stuckHiddenCount,
                captureCount = b.captureCount,
            )
        }
    }

    fun buildJournalSnapshot(
        lastCompletedRound: Int,
        verifyGateRetries: Int,
        lastVerifyFailureHint: String?,
        scratchpad: AgentWorkingScratchpad,
    ): PersistedAgentRunJournal {
        val sp = scratchpad.exportSnapshot()
        return PersistedAgentRunJournal(
            lastCompletedRound = lastCompletedRound,
            verifyGateRetries = verifyGateRetries,
            lastVerifyFailureHint = lastVerifyFailureHint,
            touchedFiles = sp.touchedFiles,
            inspectedFiles = sp.inspectedFiles,
            affectedQaTargets = sp.affectedQaTargets,
            verificationNotes = sp.verificationNotes,
            steeringDirectives = sp.steeringDirectives,
            lastSelfReviewScore = sp.lastSelfReviewScore,
            latestVerificationError = sp.latestVerificationError,
            latestBundleStats = sp.latestBundleStats,
            latestBrowserQaSummary = sp.latestBrowserQaSummary,
            scaffoldSummary = sp.scaffoldSummary,
            wroteFilesInRun = wroteFilesInRun,
            wroteUiFilesInRun = wroteUiFilesInRun,
            minorNonLayoutUiOnlyInRun = minorNonLayoutUiOnlyInRun,
            wroteInteractiveCodeInRun = wroteInteractiveCodeInRun,
            staticOrBuildVerified = staticOrBuildVerified,
            vmBuildPassedInRun = vmBuildPassedInRun,
            selfReviewRunInRun = selfReviewRunInRun,
            hasSelfReviewBlockers = hasSelfReviewBlockers,
            testPassedInRun = testPassedInRun,
            e2eFailedInRun = e2eFailedInRun,
            e2ePassedInRun = e2ePassedInRun,
            browserQaPassedInRun = browserQaPassedInRun,
            screenshotCapturedInRun = screenshotCapturedInRun,
            visualIssuesPendingInRun = visualIssuesPendingInRun,
            hasCriticalVisualBlockerInRun = hasCriticalVisualBlockerInRun,
            customUiWriteBatchCount = customUiWriteBatchCount,
            requiresMandatoryVisualScreenshot = requiresMandatoryVisualScreenshot,
            touchedRemotionInRun = touchedRemotionInRun,
            remotionRenderedInRun = remotionRenderedInRun,
            clipperCutInRun = clipperCutInRun,
            remotionRenderedVideoInRun = remotionRenderedVideoInRun,
            touchedUiPathsInRun = touchedUiPathsInRun.toList().take(64),
            softVisualPolishNotesInRun = _softVisualPolishNotesInRun.toList().take(24),
            beforeVisualBaseline = beforeVisualBaseline?.let { b ->
                PersistedVisualBaseline(
                    wcagContrastIssueCount = b.wcagContrastIssueCount,
                    clippedElementCount = b.clippedElementCount,
                    placeholderTextCount = b.placeholderTextCount,
                    unloadedFontCount = b.unloadedFontCount,
                    deadControlCount = b.deadControlCount,
                    emptySvgCount = b.emptySvgCount,
                    rawHtmlControlCount = b.rawHtmlControlCount,
                    missingCustomScrollbarCount = b.missingCustomScrollbarCount,
                    distortedImageCount = b.distortedImageCount,
                    smallTapTargetCount = b.smallTapTargetCount,
                    overlapIssueCount = b.overlapIssueCount,
                    gradientCount = b.gradientCount,
                    garishGradientCount = b.garishGradientCount,
                    stuckHiddenCount = b.stuckHiddenCount,
                    captureCount = b.captureCount,
                )
            },
            updatedAt = System.currentTimeMillis(),
        )
    }

    private val uiFileRegex = Regex("""\.(tsx|jsx|html|css|scss|vue|svelte)$""", RegexOption.IGNORE_CASE)

    private fun isRemotionScopedPath(rawPath: String): Boolean {
        val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        return norm.startsWith("src/remotion/", ignoreCase = true) ||
            norm.equals("remotion.config.ts", ignoreCase = true) ||
            norm.startsWith("public/audio/", ignoreCase = true)
    }

    private fun isWebUiPath(rawPath: String): Boolean {
        val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (!uiFileRegex.containsMatchIn(norm)) return false
        if (isReanimateMode && isRemotionScopedPath(norm)) return false
        return true
    }

    private val structuralOrStyleUiPatchRegex = Regex(
        """(<[A-Za-z][^>]*>|</[A-Za-z]|/>|\bclassName\s*=|\bclass\s*=|\bstyle\s*=|\bsrc\s*=|\bhref\s*=|\bbackgroundImage\b|\burl\s*\(|\b(?:flex|grid|display|position|width|height|min-width|max-width|min-height|max-height|margin|padding|gap|overflow|z-index|font-size|background|color)\s*:|\b(?:flex|grid|block|inline|hidden|relative|absolute|fixed|sticky|w-|h-|min-w-|max-w-|min-h-|max-h-|p-|px-|py-|pt-|pb-|pl-|pr-|m-|mx-|my-|mt-|mb-|ml-|mr-|gap-|col-|row-|text-\[|bg-\[))""",
        RegexOption.IGNORE_CASE,
    )
    private val interactiveContentRegex = Regex(
        """(onSubmit=|handleSubmit\b|useActionState\b|useMutation\b|trpc\b|createTRPC|axios\.|fetch\s*\(\s*['"`]/api/|fetch\s*\([^)]*method\s*:|/api/|express\(|FastAPI\(|sqlite|prisma|drizzle|auth/|router\.(?:get|post|put|patch|delete)\b|app\.(?:get|post|put|patch|delete)\b|@app\.(?:get|post|put|patch|delete)\b)""",
        RegexOption.IGNORE_CASE,
    )

    private fun isMinorNonLayoutUiPatch(
        toolName: String,
        args: JSONObject,
        touchedUiPaths: List<String>,
    ): Boolean {
        if (toolName != "workspace_patch_file" && toolName != "workspace_patch_files") return false
        val distinctPaths = touchedUiPaths.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (distinctPaths.size != 1) return false
        val targetPath = distinctPaths.first()
        if (targetPath.endsWith(".css", ignoreCase = true) ||
            targetPath.endsWith(".scss", ignoreCase = true) ||
            targetPath.endsWith(".sass", ignoreCase = true) ||
            targetPath.endsWith(".less", ignoreCase = true) ||
            targetPath.endsWith(".html", ignoreCase = true) ||
            targetPath.endsWith(".htm", ignoreCase = true)
        ) {
            return false
        }

        val hunks = mutableListOf<Pair<String, String>>()
        fun collectPatchObject(obj: JSONObject) {
            val arr = obj.optJSONArray("patches")
            if (arr != null && arr.length() > 0) {
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    hunks.add(p.optString("search") to p.optString("replace"))
                }
            } else if (obj.has("search") || obj.has("replace")) {
                hunks.add(obj.optString("search") to obj.optString("replace"))
            }
        }

        if (toolName == "workspace_patch_file") {
            collectPatchObject(args)
        } else {
            val filesArr = args.optJSONArray("files")
            if (filesArr != null && filesArr.length() > 1) return false
            if (filesArr != null && filesArr.length() == 1) {
                filesArr.optJSONObject(0)?.let(::collectPatchObject)
            } else {
                collectPatchObject(args)
            }
        }

        if (hunks.isEmpty() || hunks.size > 2) return false
        return hunks.all { (search, replace) ->
            search.length <= 280 &&
                replace.length <= 280 &&
                search.lineSequence().count() <= 4 &&
                replace.lineSequence().count() <= 4 &&
                !structuralOrStyleUiPatchRegex.containsMatchIn(search) &&
                !structuralOrStyleUiPatchRegex.containsMatchIn(replace) &&
                !interactiveContentRegex.containsMatchIn(search) &&
                !interactiveContentRegex.containsMatchIn(replace)
        }
    }

    private fun extractSoftIssueSnapshot(captures: JSONArray): VisualCaptureIssueSnapshot {
        var wcag = 0
        var clipped = 0
        var placeholder = 0
        var unloadedFonts = 0
        var deadControls = 0
        var emptySvgs = 0
        var rawHtmlControls = 0
        var missingScrollbars = 0
        var distortedImages = 0
        var smallTaps = 0
        var overlaps = 0
        var gradients = 0
        var garishGradients = 0
        var stuckHidden = 0
        for (i in 0 until captures.length()) {
            val c = captures.optJSONObject(i) ?: continue
            wcag += c.optInt("wcagContrastIssueCount", 0)
            clipped += c.optInt("clippedElementCount", 0)
            placeholder += c.optInt("placeholderTextCount", 0)
            unloadedFonts += c.optInt("unloadedFontCount", 0)
            deadControls += c.optInt("deadControlCount", 0)
            emptySvgs += c.optInt("emptySvgCount", 0)
            rawHtmlControls += c.optInt("rawHtmlControlCount", 0)
            distortedImages += c.optInt("distortedImageCount", 0)
            smallTaps += c.optInt("smallTapTargetCount", 0)
            overlaps += c.optInt("overlapIssueCount", 0)
            gradients += c.optInt("gradientCount", 0)
            garishGradients += c.optInt("garishGradientCount", 0)
            stuckHidden += c.optInt("stuckHiddenCount", 0)
            if (c.has("hasCustomScrollbar") && !c.optBoolean("hasCustomScrollbar", true)) {
                missingScrollbars += 1
            }
        }
        return VisualCaptureIssueSnapshot(
            wcagContrastIssueCount = wcag,
            clippedElementCount = clipped,
            placeholderTextCount = placeholder,
            unloadedFontCount = unloadedFonts,
            deadControlCount = deadControls,
            emptySvgCount = emptySvgs,
            rawHtmlControlCount = rawHtmlControls,
            missingCustomScrollbarCount = missingScrollbars,
            distortedImageCount = distortedImages,
            smallTapTargetCount = smallTaps,
            overlapIssueCount = overlaps,
            gradientCount = gradients,
            garishGradientCount = garishGradients,
            stuckHiddenCount = stuckHidden,
            captureCount = captures.length().coerceAtLeast(1),
        )
    }

    private fun hasSevereCaptureIssue(captures: JSONArray): Boolean {
        for (i in 0 until captures.length()) {
            val c = captures.optJSONObject(i) ?: continue
            val consoleErrs = c.optJSONArray("consoleErrors")?.length() ?: 0
            val pageErrs = c.optJSONArray("pageErrors")?.length() ?: 0
            val httpErrs = c.optJSONArray("httpErrors")?.length() ?: 0
            val actErrs = c.optJSONArray("actionErrors")?.length() ?: 0
            val overflow = c.optInt("horizontalOverflowPx", 0)
            val rootLen = c.optInt("rootTextLength", 1)
            val brokenImg = c.optInt("brokenImageCount", 0)
            val overlap = c.optInt("overlapIssueCount", 0)
            val distorted = c.optInt("distortedImageCount", 0)
            val maxLongTaskMs = c.optInt("maxLongTaskMs", 0)
            val cls = c.optDouble("clsScore", 0.0)
            if (consoleErrs > 0 || pageErrs > 0 || httpErrs > 0 || actErrs > 0 ||
                overflow > 0 || rootLen == 0 || brokenImg > 0 || overlap > 0 || distorted > 0 ||
                maxLongTaskMs >= 250 || (!cls.isNaN() && cls > 0.25)
            ) {
                return true
            }
        }
        return false
    }

    private fun extractAllTouchedPaths(toolName: String, args: JSONObject, result: AgentToolResult): List<String> {
        return when (toolName) {
            "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank()) listOf(p) else emptyList()
            }
            "workspace_write_files", "workspace_patch_files" -> {
                val collected = linkedSetOf<String>()
                val singleArg = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (singleArg.isNotBlank()) collected.add(singleArg)
                val filesArr = args.optJSONArray("files")
                if (filesArr != null) {
                    for (idx in 0 until filesArr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(
                            filesArr.optJSONObject(idx)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) collected.add(p)
                    }
                }
                val writtenArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                if (writtenArr != null) {
                    for (idx in 0 until writtenArr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(
                            writtenArr.optJSONObject(idx)?.optString("path").orEmpty(),
                        )
                        if (p.isNotBlank()) collected.add(p)
                    }
                }
                collected.toList()
            }
            "delegate_subagent" -> {
                val stagedArr = result.json.optJSONArray("stagedFiles")
                buildList {
                    if (stagedArr != null) {
                        for (idx in 0 until stagedArr.length()) {
                            val p = WorkspaceEngine.normalizeWorkspacePath(stagedArr.optString(idx))
                            if (p.isNotBlank()) add(p)
                        }
                    }
                }
            }
            else -> emptyList()
        }
    }

    private fun extractTouchedUiPaths(toolName: String, args: JSONObject, result: AgentToolResult): List<String> {
        return when (toolName) {
            "workspace_init_project" -> {
                val tpl = args.optString("template", "vite-react-ts")
                val normTpl = WorkspaceEngine.normalizeTemplateId(tpl)
                if (normTpl != "remotion" && !WorkspaceEngine.isBackendOnlyTemplate(tpl)) {
                    listOf("index.html")
                } else {
                    emptyList()
                }
            }
            "generate_web_asset" -> if (isReanimateMode) emptyList() else listOf("public/web-asset")
            "workspace_write_file", "workspace_patch_file" -> {
                val p = args.optString("path").trim()
                if (isWebUiPath(p)) listOf(p) else emptyList()
            }
            "workspace_write_files", "workspace_patch_files" -> {
                val collected = linkedSetOf<String>()
                val singleArg = args.optString("path").trim()
                if (isWebUiPath(singleArg)) collected.add(singleArg)
                val filesArr = args.optJSONArray("files")
                if (filesArr != null) {
                    for (idx in 0 until filesArr.length()) {
                        val p = filesArr.optJSONObject(idx)?.optString("path").orEmpty().trim()
                        if (isWebUiPath(p)) collected.add(p)
                    }
                }
                val writtenArr = result.json.optJSONArray("written") ?: result.json.optJSONArray("patched")
                if (writtenArr != null) {
                    for (idx in 0 until writtenArr.length()) {
                        val p = writtenArr.optJSONObject(idx)?.optString("path").orEmpty().trim()
                        if (isWebUiPath(p)) collected.add(p)
                    }
                }
                collected.toList()
            }
            "workspace_rollback", "workspace_snapshot" -> {
                if (!result.json.optBoolean("changed", false)) {
                    emptyList()
                } else {
                    val restored = result.json.optJSONArray("restoredFiles")
                    buildList {
                        if (restored != null) {
                            for (idx in 0 until restored.length()) {
                                val p = restored.optString(idx).trim()
                                if (isWebUiPath(p)) add(p)
                            }
                        }
                    }
                }
            }
            else -> emptyList()
        }
    }

    private fun touchesInteractiveFlow(toolName: String, args: JSONObject): Boolean {
        return when (toolName) {
            "workspace_write_file" -> interactiveContentRegex.containsMatchIn(args.optString("content"))
            "workspace_patch_file" -> interactiveContentRegex.containsMatchIn(args.optString("replace"))
            "workspace_write_files" -> {
                val arr = args.optJSONArray("files")
                val arrMatch = arr != null && (0 until arr.length()).any { i ->
                    interactiveContentRegex.containsMatchIn(arr.optJSONObject(i)?.optString("content").orEmpty())
                }
                arrMatch || interactiveContentRegex.containsMatchIn(args.optString("content"))
            }
            "workspace_patch_files" -> {
                val arr = args.optJSONArray("files")
                val arrMatch = arr != null && (0 until arr.length()).any { i ->
                    val item = arr.optJSONObject(i)
                    val direct = interactiveContentRegex.containsMatchIn(item?.optString("replace").orEmpty())
                    val patchesArr = item?.optJSONArray("patches")
                    val nested = patchesArr != null && (0 until patchesArr.length()).any { j ->
                        interactiveContentRegex.containsMatchIn(patchesArr.optJSONObject(j)?.optString("replace").orEmpty())
                    }
                    direct || nested
                }
                val topPatches = args.optJSONArray("patches")
                val topNested = topPatches != null && (0 until topPatches.length()).any { j ->
                    interactiveContentRegex.containsMatchIn(topPatches.optJSONObject(j)?.optString("replace").orEmpty())
                }
                arrMatch || topNested || interactiveContentRegex.containsMatchIn(args.optString("replace"))
            }
            else -> false
        }
    }

    fun recordToolOutcome(
        toolName: String,
        args: JSONObject,
        result: AgentToolResult,
        mutatingTools: Set<String> = DEFAULT_MUTATING_TOOLS,
    ) {
        val ok = result.ok
        val stagedArr = result.json.optJSONArray("stagedFiles")
        val subAgentWroteFiles = ok && toolName == "delegate_subagent" && (
            (stagedArr?.length() ?: 0) > 0 || result.json.optBoolean("workspaceUpdated", false)
            )
        val isSnapshotRollback = toolName == "workspace_snapshot" && isWorkspaceSnapshotRollback(args)
        val clipperAct = args.optString("action", "").trim().lowercase()
        val isClipperWorkspaceWrite = toolName == "sandbox_video_clipper" && (
            clipperAct == "cut_clip" ||
                (clipperAct == "transcribe" && args.optBoolean("writeCaptionsTs", false))
            )
        if (ok && (
                toolName in setOf(
                    "workspace_init_project",
                    "workspace_write_file",
                    "workspace_write_files",
                    "workspace_patch_file",
                    "workspace_patch_files",
                    "generate_web_asset",
                    "generate_remotion_audio",
                    "sandbox_install_packages",
                ) ||
                    isClipperWorkspaceWrite ||
                    ((toolName == "workspace_rollback" || isSnapshotRollback) && result.json.optBoolean("changed", false)) ||
                    (toolName == "sandbox_sync_vm" && args.optString("direction", "pull").trim().lowercase() == "pull" && result.json.optInt("pulledCount", 0) > 0) ||
                    subAgentWroteFiles
                )
        ) {
            wroteFilesInRun = true
        }
        val touchedAllPaths = if (ok) extractAllTouchedPaths(toolName, args, result) else emptyList()
        val initRemotionTemplate = ok &&
            toolName == "workspace_init_project" &&
            WorkspaceEngine.normalizeTemplateId(
                args.optString("template", "vite-react-ts"),
            ) == "remotion"
        val touchedRemotionAssetOrCode = ok && (
            initRemotionTemplate ||
                toolName == "generate_remotion_audio" ||
                isClipperWorkspaceWrite ||
                (isReanimateMode && toolName == "generate_web_asset") ||
                touchedAllPaths.any { isRemotionScopedPath(it) }
            )
        if (touchedRemotionAssetOrCode) {
            touchedRemotionInRun = true
            if (isClipperWorkspaceWrite) {
                remotionRenderedInRun = false
                remotionRenderedVideoInRun = false
                if (clipperAct == "cut_clip") {
                    clipperCutInRun = true
                }
            }
        }
        val directUiPaths = if (ok) extractTouchedUiPaths(toolName, args, result) else emptyList()
        val subAgentUiPaths = if (subAgentWroteFiles && stagedArr != null) {
            (0 until stagedArr.length())
                .map { stagedArr.optString(it).trim() }
                .filter { isWebUiPath(it) }
        } else {
            emptyList()
        }
        val allTouchedUiPaths = directUiPaths + subAgentUiPaths
        val touchedUi = allTouchedUiPaths.isNotEmpty()
        if (touchedUi) {
            val wasUiWrittenBefore = wroteUiFilesInRun
            val singlePath = allTouchedUiPaths.distinct().singleOrNull()
            val allSameSinglePath = singlePath != null &&
                (touchedUiPathsInRun.isEmpty() || touchedUiPathsInRun.all { it == singlePath })
            val isMinorUiPatch = !wroteInteractiveCodeInRun &&
                !touchesInteractiveFlow(toolName, args) &&
                isMinorNonLayoutUiPatch(toolName, args, allTouchedUiPaths)
            val nextMinorOnly = if (!wasUiWrittenBefore) {
                isMinorUiPatch
            } else {
                minorNonLayoutUiOnlyInRun && isMinorUiPatch && allSameSinglePath
            }
            minorNonLayoutUiOnlyInRun = nextMinorOnly
            wroteUiFilesInRun = true
            if (!nextMinorOnly) {
                browserQaPassedInRun = false
                screenshotCapturedInRun = false
            }
            touchedUiPathsInRun.addAll(allTouchedUiPaths)
            if (toolName != "workspace_init_project") {
                customUiWriteBatchCount += 1
            }
            val touchedStyleOrHtml = allTouchedUiPaths.any { path ->
                path.endsWith(".css", ignoreCase = true) ||
                    path.endsWith(".scss", ignoreCase = true) ||
                    path.endsWith(".html", ignoreCase = true)
            }
            if (!nextMinorOnly && (
                    toolName == "workspace_init_project" ||
                        toolName == "generate_web_asset" ||
                        touchedStyleOrHtml ||
                        touchedUiPathsInRun.size >= 2
                    )
            ) {
                requiresMandatoryVisualScreenshot = true
            }
        }
        val remotionOnlyMutation = isReanimateMode &&
            touchedAllPaths.isNotEmpty() &&
            touchedAllPaths.all { isRemotionScopedPath(it) }
        if (ok && !remotionOnlyMutation && touchesInteractiveFlow(toolName, args)) {
            wroteInteractiveCodeInRun = true
        }
        staticOrBuildVerified = if (subAgentWroteFiles) {
            false
        } else {
            updateVerifiedStateAfterTool(
                currentVerified = staticOrBuildVerified,
                toolName = toolName,
                args = args,
                ok = ok,
                mutatingTools = mutatingTools,
            )
        }
        if (ok && (isActionAwareMutatingToolCall(toolName, args, mutatingTools) || subAgentWroteFiles)) {
            vmBuildPassedInRun = false
            testPassedInRun = false
            e2ePassedInRun = false
            remotionRenderedInRun = false
            remotionRenderedVideoInRun = false
            hasSelfReviewBlockers = false
        }
        when (toolName) {
            "workspace_self_review" -> {
                selfReviewRunInRun = true
                hasSelfReviewBlockers = (result.json.optJSONArray("blockers")?.length() ?: 0) > 0
            }
            "workspace_verify_project" -> {
                val ct = args.optString("checkType", "all").trim().lowercase()
                when (ct) {
                    "static" -> {
                        selfReviewRunInRun = true
                        hasSelfReviewBlockers = (result.json.optJSONArray("blockers")?.length() ?: 0) > 0
                    }
                    "test" -> {
                        testPassedInRun = ok
                    }
                    else -> {
                        vmBuildPassedInRun = ok && (result.json.optBoolean("vmBuildRan", false) || ct == "build")
                        val srObj = result.json.optJSONObject("selfReview")
                        if (srObj != null) {
                            selfReviewRunInRun = true
                            hasSelfReviewBlockers = (srObj.optJSONArray("blockers")?.length() ?: 0) > 0
                        }
                    }
                }
            }
            "sandbox_check_project" -> {
                val ct = args.optString("checkType", "all").trim().lowercase()
                if (ct == "test") {
                    testPassedInRun = ok
                } else if (ct in setOf("all", "build", "")) {
                    vmBuildPassedInRun = ok
                }
            }
            "sandbox_e2e_verify" -> {
                val browserRan = result.json.optBoolean("browserRan", true)
                if (ok) {
                    e2ePassedInRun = true
                    e2eFailedInRun = false
                    if (browserRan) {
                        val domClean = result.json.optInt("brokenImageCount", 0) == 0 &&
                            result.json.optInt("horizontalOverflowPx", 0) == 0 &&
                            result.json.optInt("clippedElementCount", 0) == 0 &&
                            result.json.optInt("wcagContrastIssueCount", 0) == 0 &&
                            result.json.optInt("placeholderTextCount", 0) == 0
                        if (domClean) {
                            browserQaPassedInRun = true
                        }
                    }
                } else {
                    e2eFailedInRun = true
                    e2ePassedInRun = false
                    if (browserRan) browserQaPassedInRun = false
                }
            }
            "sandbox_capture_screenshot" -> {
                if (ok) {
                    val phase = result.json.optString("phase", args.optString("phase", "check"))
                        .trim()
                        .lowercase()
                    val capturesArr = result.json.optJSONArray("captures")
                    if (phase == "before") {
                        if (capturesArr != null && capturesArr.length() > 0) {
                            beforeVisualBaseline = extractSoftIssueSnapshot(capturesArr)
                        }
                        visualIssuesPendingInRun = false
                        hasCriticalVisualBlockerInRun = false
                        _softVisualPolishNotesInRun.clear()
                        _advisoryVisualNotesInRun.clear()
                        browserQaPassedInRun = false
                    } else {
                        _softVisualPolishNotesInRun.clear()
                        _advisoryVisualNotesInRun.clear()
                        val (hasCritical, hasSoftPolish) = if (capturesArr != null && capturesArr.length() > 0) {
                            val severe = hasSevereCaptureIssue(capturesArr)
                            val snap = extractSoftIssueSnapshot(capturesArr)
                            val base = beforeVisualBaseline
                            val baseN = (base?.captureCount ?: 1).coerceAtLeast(1)
                            val snapN = snap.captureCount.coerceAtLeast(1)
                            fun exceededOrRegressed(cur: Int, prev: Int?, minAbsolute: Int = 1): Boolean =
                                if (prev == null) {
                                    cur >= minAbsolute
                                } else {
                                    cur.toLong() * baseN > prev.toLong() * snapN
                                }

                            val criticalRegressionOrNew =
                                exceededOrRegressed(snap.wcagContrastIssueCount, base?.wcagContrastIssueCount) ||
                                    exceededOrRegressed(snap.clippedElementCount, base?.clippedElementCount) ||
                                    exceededOrRegressed(snap.placeholderTextCount, base?.placeholderTextCount) ||
                                    exceededOrRegressed(snap.distortedImageCount, base?.distortedImageCount) ||
                                    exceededOrRegressed(snap.overlapIssueCount, base?.overlapIssueCount) ||
                                    exceededOrRegressed(snap.stuckHiddenCount, base?.stuckHiddenCount) ||
                                    (!allowGradients && exceededOrRegressed(snap.gradientCount, base?.gradientCount)) ||
                                    (!allowMultiStopGradients && exceededOrRegressed(snap.garishGradientCount, base?.garishGradientCount))

                            if (exceededOrRegressed(snap.rawHtmlControlCount, base?.rawHtmlControlCount)) {
                                _softVisualPolishNotesInRun.add("${snap.rawHtmlControlCount} kontrol HTML bawaan browser")
                            }
                            if (exceededOrRegressed(snap.missingCustomScrollbarCount, base?.missingCustomScrollbarCount)) {
                                _softVisualPolishNotesInRun.add("scrollbar default OS belum custom thin scrollbar")
                            }
                            if (exceededOrRegressed(snap.unloadedFontCount, base?.unloadedFontCount)) {
                                _advisoryVisualNotesInRun.add("${snap.unloadedFontCount} custom font belum termuat")
                            }
                            if (exceededOrRegressed(snap.deadControlCount, base?.deadControlCount, minAbsolute = 2)) {
                                _advisoryVisualNotesInRun.add("${snap.deadControlCount} kontrol/tautan placeholder (#)")
                            }
                            if (exceededOrRegressed(snap.emptySvgCount, base?.emptySvgCount, minAbsolute = 2)) {
                                _advisoryVisualNotesInRun.add("${snap.emptySvgCount} SVG kosong")
                            }
                            if (exceededOrRegressed(snap.smallTapTargetCount, base?.smallTapTargetCount, minAbsolute = 3)) {
                                _advisoryVisualNotesInRun.add("${snap.smallTapTargetCount} target sentuh mobile < 44px")
                            }
                            (severe || criticalRegressionOrNew) to _softVisualPolishNotesInRun.isNotEmpty()
                        } else {
                            val fallbackIssue = result.json.optBoolean("hasVisualOrRuntimeIssues", false)
                            fallbackIssue to false
                        }
                        val hasBlockingIssues = hasCritical || hasSoftPolish
                        hasCriticalVisualBlockerInRun = hasCritical
                        visualIssuesPendingInRun = hasBlockingIssues
                        browserQaPassedInRun = !hasBlockingIssues
                        screenshotCapturedInRun = !hasCritical
                    }
                }
            }
            "sandbox_render_remotion" -> {
                val rType = args.optString("renderType", result.json.optString("renderType", "video"))
                    .trim()
                    .lowercase()
                remotionRenderedInRun = ok
                if (rType == "video" || rType.isBlank()) {
                    remotionRenderedVideoInRun = ok
                }
            }
        }
    }

    fun hasRealTestScript(workspace: VirtualWorkspace?): Boolean {
        val files = workspace?.files ?: return false
        return files.entries.any { (path, wf) ->
            if (path == "package.json" || path.endsWith("/package.json")) {
                runCatching {
                    val scripts = JSONObject(wf.content).optJSONObject("scripts") ?: return@runCatching false
                    val testScript = scripts.optString("test", "").trim()
                    testScript.isNotBlank() && !testScript.contains("no test specified", ignoreCase = true)
                }.getOrDefault(false)
            } else {
                false
            }
        }
    }

    fun missingGateRequirements(
        daytonaActive: Boolean,
        workspace: VirtualWorkspace?,
        allowSoftPolishSkip: Boolean = false,
    ): List<String> {
        if (!wroteFilesInRun) return emptyList()
        val missing = mutableListOf<String>()
        if (!staticOrBuildVerified) {
            missing.add("Jalankan `workspace_verify_project` hingga `ok=true` setelah perubahan kode terakhir")
        }
        if (selfReviewRunInRun && hasSelfReviewBlockers) {
            missing.add("Perbaiki temuan blocker dari `workspace_verify_project` (kontrak file/API/dependensi) lalu verifikasi ulang")
        }
        if (daytonaActive && hasRealTestScript(workspace) && !testPassedInRun) {
            missing.add("Jalankan `workspace_verify_project(checkType=\"test\")` karena proyek memiliki script `test` di `package.json`")
        }
        if (e2eFailedInRun && !e2ePassedInRun) {
            missing.add("Perbaiki kegagalan E2E/API dan jalankan ulang `sandbox_e2e_verify` hingga lolos")
        }
        if (daytonaActive && wroteInteractiveCodeInRun && !e2ePassedInRun && !e2eFailedInRun) {
            missing.add("Jalankan `sandbox_e2e_verify` untuk memverifikasi form/alur interaktif atau endpoint API yang baru ditulis")
        }
        if (daytonaActive && touchedRemotionInRun) {
            val edlQualityFindings = inspectRemotionEdlQuality(workspace)
            if (edlQualityFindings.isNotEmpty()) {
                if (allowSoftPolishSkip) {
                    edlQualityFindings.forEach { note ->
                        if (!_advisoryVisualNotesInRun.contains(note)) {
                            _advisoryVisualNotesInRun.add(note)
                        }
                    }
                } else {
                    missing.addAll(edlQualityFindings)
                }
            }
            if (clipperCutInRun && !remotionRenderedVideoInRun) {
                missing.add("Jalankan `sandbox_render_remotion(renderType=\"video\", compositionId=\"MainVideo\", scale=1.0, muted=false)` untuk menghasilkan file MP4 final ber-audio nyata (bukan hanya still preview) setelah `cut_clip` selesai")
            } else if (!remotionRenderedInRun) {
                missing.add("Jalankan `sandbox_render_remotion(renderType=\"still\")` (atau `renderType=\"video\"`) untuk memverifikasi hasil render visual komposisi Remotion sebelum selesai")
            }
        }
        val effectiveVisualPending = visualIssuesPendingInRun && !(allowSoftPolishSkip && !hasCriticalVisualBlockerInRun)
        val effectiveBrowserQaPassed = browserQaPassedInRun || (allowSoftPolishSkip && !hasCriticalVisualBlockerInRun && _softVisualPolishNotesInRun.isNotEmpty())
        if (effectiveVisualPending) {
            val softHint = if (!hasCriticalVisualBlockerInRun && _softVisualPolishNotesInRun.isNotEmpty()) {
                " (${_softVisualPolishNotesInRun.joinToString(", ")})"
            } else {
                ""
            }
            missing.add("Perbaiki temuan visual/console/DOM pada screenshot terakhir$softHint, verifikasi build, lalu ambil ulang `sandbox_capture_screenshot(..., phase=\"after\")`")
        }
        val requiresBrowserQa = wroteUiFilesInRun && (
            !minorNonLayoutUiOnlyInRun ||
                wroteInteractiveCodeInRun ||
                requiresMandatoryVisualScreenshot ||
                touchedUiPathsInRun.size >= 2
            )
        if (daytonaActive && requiresBrowserQa && !effectiveBrowserQaPassed && !effectiveVisualPending) {
            missing.add("Jalankan audit real-browser (`sandbox_capture_screenshot` atau `sandbox_e2e_verify`) untuk memverifikasi layout Desktop/Mobile, gambar, dan bebas error runtime")
        } else if (daytonaActive && requiresBrowserQa && requiresMandatoryVisualScreenshot && !screenshotCapturedInRun && !effectiveVisualPending) {
            missing.add("Ambil inspeksi visual multimodal wajib menggunakan `sandbox_capture_screenshot` (Desktop & Mobile) sebelum finalisasi UI")
        }
        return missing
    }

    internal fun inspectRemotionEdlQuality(workspace: VirtualWorkspace?): List<String> {
        val edlContent = workspace?.files?.entries
            ?.firstOrNull { (path, _) ->
                val norm = path.replace('\\', '/').trimStart('/')
                norm == "src/remotion/edl.ts" || norm.endsWith("/src/remotion/edl.ts")
            }
            ?.value
            ?.content
            ?: return emptyList()
        if (edlContent.isBlank()) return emptyList()
        val defaultIdx = edlContent.indexOf("export const DEFAULT_EDL")
        if (defaultIdx < 0) return emptyList()
        val edlBlock = edlContent.substring(defaultIdx)
        val clipsBody = extractTsPropertyArrayBody(edlBlock, "clips") ?: return emptyList()
        if (clipsBody.isBlank()) return emptyList()

        val clipObjects = splitTopLevelTsObjects(clipsBody)
        if (clipObjects.isEmpty()) return emptyList()

        val findings = mutableListOf<String>()
        val beatArrayKeys = listOf(
            "videoEffects",
            "zoomEvents",
            "kineticTitles",
            "cutaways",
            "callouts",
            "annotations",
            "stickers",
            "beatEffects",
            "sfxEvents",
        )
        val durationRegex = Regex("""durationSec\s*:\s*([0-9]+(?:\.[0-9]+)?)""")
        val faceCountGe2Regex = Regex("""faceCount\s*:\s*([2-9]|[1-9][0-9]+)""")
        val hardContainRegex = Regex("""objectFit\s*:\s*['"]contain['"]""")

        for (clipObj in clipObjects) {
            val segmentsBody = extractTsPropertyArrayBody(clipObj, "segments") ?: continue
            val segmentObjects = splitTopLevelTsObjects(segmentsBody)
                .filter { it.contains("sourcePath") }
            if (segmentObjects.isEmpty()) continue

            val totalDurationSec = segmentObjects.sumOf { seg ->
                durationRegex.find(seg)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            }
            val editorialBeatCount = beatArrayKeys.sumOf { key ->
                val body = extractTsPropertyArrayBody(clipObj, key)
                if (body.isNullOrBlank()) 0 else splitTopLevelTsObjects(body).size
            }

            if (segmentObjects.size == 1 && totalDurationSec >= 25.0 && editorialBeatCount < 2) {
                findings.add(
                    "Kualitas EDL kurang dinamis: klip hanya berisi 1 segmen datar (${"%.0f".format(totalDurationSec)}s) dengan $editorialBeatCount beat editorial. Pecah segmen sesuai alur setup–punchline/reaksi (atau potong jeda) dan tambahkan minimal 2 beat (`videoEffects`, `zoomEvents`, `kineticTitles`, `cutaways`, `sfxEvents`, atau `callouts`).",
                )
            }

            val usesHardContain = hardContainRegex.containsMatchIn(clipObj)
            val wideShotBody = extractTsPropertyArrayBody(clipObj, "wideShotRanges")
            val hasWideShotRanges = !wideShotBody.isNullOrBlank() && splitTopLevelTsObjects(wideShotBody).isNotEmpty()
            val hasWideShotLayout = Regex("""wideShotLayout\s*:\s*['"](?:auto|grid-2|grid-3|contain)['"]""").containsMatchIn(clipObj)
            val hasMultiFaceKeyframe = faceCountGe2Regex.containsMatchIn(clipObj)
            if (usesHardContain && !hasWideShotRanges && !hasWideShotLayout && !hasMultiFaceKeyframe) {
                findings.add(
                    "EDL mengunci `objectFit: 'contain'` tanpa `wideShotRanges`/`wideShotLayout` multi-pembicara sehingga close-up 1 orang terjebak di letterbox. Gunakan `objectFit: 'cover'` untuk 1 orang dan `wideShotRanges` + `wideShotLayout: 'auto'|'grid-2'|'grid-3'` untuk wide-shot 2–3+ orang.",
                )
            }
        }
        return findings
    }

    private fun extractTsPropertyArrayBody(source: String, propertyName: String): String? {
        val pattern = Regex("""\b${Regex.escape(propertyName)}\s*:\s*\[""")
        val match = pattern.find(source) ?: return null
        val openIdx = match.range.last
        var depth = 0
        var inSingle = false
        var inDouble = false
        var inTemplate = false
        var escaped = false
        var i = openIdx
        while (i < source.length) {
            val ch = source[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (ch == '\\' && (inSingle || inDouble || inTemplate)) {
                escaped = true
                i++
                continue
            }
            when {
                inSingle -> if (ch == '\'') inSingle = false
                inDouble -> if (ch == '"') inDouble = false
                inTemplate -> if (ch == '`') inTemplate = false
                ch == '\'' -> inSingle = true
                ch == '"' -> inDouble = true
                ch == '`' -> inTemplate = true
                ch == '[' -> depth++
                ch == ']' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(openIdx + 1, i).trim()
                    }
                }
            }
            i++
        }
        return null
    }

    private fun splitTopLevelTsObjects(arrayBody: String): List<String> {
        val objects = mutableListOf<String>()
        var depth = 0
        var objStart = -1
        var inSingle = false
        var inDouble = false
        var inTemplate = false
        var escaped = false
        var i = 0
        while (i < arrayBody.length) {
            val ch = arrayBody[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (ch == '\\' && (inSingle || inDouble || inTemplate)) {
                escaped = true
                i++
                continue
            }
            when {
                inSingle -> if (ch == '\'') inSingle = false
                inDouble -> if (ch == '"') inDouble = false
                inTemplate -> if (ch == '`') inTemplate = false
                ch == '\'' -> inSingle = true
                ch == '"' -> inDouble = true
                ch == '`' -> inTemplate = true
                ch == '{' -> {
                    if (depth == 0) objStart = i
                    depth++
                }
                ch == '}' -> {
                    depth--
                    if (depth == 0 && objStart >= 0) {
                        objects.add(arrayBody.substring(objStart, i + 1))
                        objStart = -1
                    }
                }
            }
            i++
        }
        return objects
    }
}
