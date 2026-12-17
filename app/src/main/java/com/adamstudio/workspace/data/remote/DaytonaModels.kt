package com.adamstudio.workspace.data.remote

data class DaytonaExecResult(
    val exitCode: Int,
    val output: String,
    val toolboxBaseUrl: String,
)

data class DaytonaDeployResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val previewUrl: String? = null,
    val previewToken: String? = null,
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaCloneResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val files: List<Pair<String, String>> = emptyList(),
    val allPaths: List<String> = emptyList(),
    val totalFiles: Int = 0,
    val previewUrl: String? = null,
    val previewToken: String? = null,
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaSandboxSummary(
    val id: String,
    val state: String,
    val name: String? = null,
    val cpu: Int? = null,
    val memory: Int? = null,
    val disk: Int? = null,
    val snapshot: String? = null,
    val isPublic: Boolean = false,
    val autoStopInterval: Int? = null,
    val autoArchiveInterval: Int? = null,
    val autoDeleteInterval: Int? = null,
    val createdAt: String? = null,
    val labels: Map<String, String> = emptyMap(),
)

data class DaytonaCreateSandboxRequest(
    val name: String? = null,
    val snapshot: String? = "daytona-large",
    val language: String? = "typescript",
    val isPublic: Boolean = true,
    val autoStopInterval: Int = 15,
    val autoArchiveInterval: Int? = null,
    val autoDeleteInterval: Int? = -1,
    val cpu: Int? = null,
    val memory: Int? = null,
    val disk: Int? = null,
    val labels: Map<String, String> = emptyMap(),
)

data class DaytonaHostingStatus(
    val ok: Boolean,
    val sandboxId: String? = null,
    val mode: String = "dev", // dev | production
    val port: Int = 5173,
    val apiPort: Int? = null,
    val hostingUrl: String? = null,
    val previewToken: String? = null,
    val tunnelUrl: String? = null,
    val tunnelProvider: String? = null,
    val supervisorAlive: Boolean = false,
    val pid: String? = null,
    val restartCount: Int = 0,
    val stackSummary: String = "",
    val listeningPorts: List<Int> = emptyList(),
    val autoStartOnBoot: Boolean = false,
    val alwaysOnEnabled: Boolean = false,
    val isPublic: Boolean = true,
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaTunnelResult(
    val url: String,
    val provider: String, // cloudflare | cloudflare-named | localhost.run | pinggy
)

data class DaytonaHostingHealth(
    val ok: Boolean,
    val sandboxId: String,
    val port: Int,
    val httpStatus: Int = 0,
    val latencyMs: Long = 0L,
    val listening: Boolean = false,
    val detail: String = "",
)

data class DaytonaVmTelemetry(
    val sandboxId: String,
    val state: String = "started",
    val cwd: String = "~/adam-app",
    val nodeVersion: String = "-",
    val npmVersion: String = "-",
    val pythonVersion: String = "-",
    val gitVersion: String = "-",
    val cpuLoad: String = "-",
    val memoryUsedMb: Int = 0,
    val memoryTotalMb: Int = 0,
    val diskUsedPct: Int = 0,
    val diskSummary: String = "-",
    val devServerRunning: Boolean = false,
    val devServerPid: String? = null,
    val listeningPorts: List<Int> = emptyList(),
    val workspaceFileCount: Int = 0,
    val gitBranch: String? = null,
    val gitDirtyCount: Int = 0,
    val isPublic: Boolean = true,
    val autoStopInterval: Int? = null,
    val autoArchiveInterval: Int? = null,
    val autoDeleteInterval: Int? = null,
    val hostingMode: String? = null,
    val hostingSupervisorAlive: Boolean = false,
    val hostingRestartCount: Int = 0,
    val hostingTunnelUrl: String? = null,
    val hostingTunnelProvider: String? = null,
    val probedAt: Long = System.currentTimeMillis(),
)

data class DaytonaScreenshotAction(
    val type: String, // click | hover | fill | scroll_to | wait
    val selector: String? = null,
    val text: String? = null,
    val value: String? = null,
    val ms: Int? = null,
)

data class DaytonaScreenshotCapture(
    val viewport: String,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val base64Data: String,
    val documentTitle: String = "",
    val consoleErrors: List<String> = emptyList(),
    val pageErrors: List<String> = emptyList(),
    val httpErrors: List<String> = emptyList(),
    val horizontalOverflowPx: Int = 0,
    val rootTextLength: Int = 0,
    val captureMode: String = "viewport",
    val matchedTarget: String? = null,
    val scrollY: Int = 0,
    val documentHeight: Int = 0,
    val discoveredSections: List<String> = emptyList(),
    val actionErrors: List<String> = emptyList(),
    val brokenImageCount: Int = 0,
    val brokenImageUrls: List<String> = emptyList(),
    val emptySvgCount: Int = 0,
    val clippedElementCount: Int = 0,
    val clippedDetails: List<String> = emptyList(),
    val deadControlCount: Int = 0,
    val missingLabelCount: Int = 0,
    val unloadedFontCount: Int = 0,
    val clsScore: Double = 0.0,
    val loadTimeMs: Long = 0L,
    val domNodeCount: Int = 0,
    val heavyAssetCount: Int = 0,
    val wcagContrastIssueCount: Int = 0,
    val wcagContrastDetails: List<String> = emptyList(),
    val placeholderTextCount: Int = 0,
    val interactiveProbeNote: String? = null,
    val domAuditWarnings: List<String> = emptyList(),
    val rawHtmlControlCount: Int = 0,
    val hasCustomScrollbar: Boolean = true,
    val lcpMs: Long = 0L,
    val longTaskCount: Int = 0,
    val maxLongTaskMs: Int = 0,
    val distortedImageCount: Int = 0,
    val smallTapTargetCount: Int = 0,
    val overlapIssueCount: Int = 0,
    val gradientCount: Int = 0,
    val garishGradientCount: Int = 0,
    val stuckHiddenCount: Int = 0,
    val themeProbeNote: String? = null,
)

data class DaytonaScreenshotResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val previewUrl: String? = null,
    val previewToken: String? = null,
    val hostingMode: String? = null,
    val captures: List<DaytonaScreenshotCapture> = emptyList(),
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaLogResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val devLogTail: String = "",
    val extraLogs: Map<String, String> = emptyMap(),
    val serverAlive: Boolean = false,
    val activePids: List<String> = emptyList(),
    val listeningPorts: List<Int> = emptyList(),
    val message: String? = null,
    val output: String? = null,
)

data class DaytonaE2eStep(
    val type: String, // click | fill | clear | check | uncheck | hover | scroll_to | wait | wait_for | select | press | goto | reload | assert
    val selector: String? = null,
    val text: String? = null,
    val value: String? = null,
    val ms: Int? = null,
    val assertType: String? = null,
    val expected: String? = null,
)

data class DaytonaE2eAssertion(
    val type: String, // textVisible | textAbsent | selectorVisible | selectorHidden | urlContains | valueEquals | elementCount | hasClass | attributeEquals
    val selector: String? = null,
    val text: String? = null,
    val expected: String? = null,
)

data class DaytonaE2eApiCheck(
    val method: String = "GET",
    val path: String,
    val expectedStatus: Int = 200,
    val bodyContains: String? = null,
    val jsonBody: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val jsonHasKeys: List<String> = emptyList(),
    val jsonContains: String? = null,
    val extract: Map<String, String> = emptyMap(),
)

data class DaytonaE2eCheckResult(
    val kind: String, // assertion | api
    val target: String,
    val passed: Boolean,
    val detail: String = "",
)

data class DaytonaE2eResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val url: String = "",
    val browserRan: Boolean = true,
    val viewportsTested: List<String> = emptyList(),
    val passedAssertions: Int = 0,
    val failedAssertions: Int = 0,
    val passedApiChecks: Int = 0,
    val failedApiChecks: Int = 0,
    val results: List<DaytonaE2eCheckResult> = emptyList(),
    val consoleErrors: List<String> = emptyList(),
    val pageErrors: List<String> = emptyList(),
    val httpErrors: List<String> = emptyList(),
    val actionErrors: List<String> = emptyList(),
    val pageTextPreview: String = "",
    val brokenImageCount: Int = 0,
    val clippedElementCount: Int = 0,
    val horizontalOverflowPx: Int = 0,
    val clsScore: Double = 0.0,
    val loadTimeMs: Long = 0L,
    val wcagContrastIssueCount: Int = 0,
    val placeholderTextCount: Int = 0,
    val domAuditWarnings: List<String> = emptyList(),
    val rawHtmlControlCount: Int = 0,
    val hasCustomScrollbar: Boolean = true,
    val previewUrl: String? = null,
    val previewToken: String? = null,
    val hostingMode: String? = null,
    val serverLogTail: String? = null,
    val message: String? = null,
    val output: String? = null,
)

