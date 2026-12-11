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
    val cpu: Int? = null,
    val memory: Int? = null,
    val disk: Int? = null,
    val snapshot: String? = null,
    val isPublic: Boolean = false,
    val autoStopInterval: Int? = null,
    val createdAt: String? = null,
    val labels: Map<String, String> = emptyMap(),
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
)

data class DaytonaScreenshotResult(
    val ok: Boolean,
    val sandboxId: String? = null,
    val captures: List<DaytonaScreenshotCapture> = emptyList(),
    val message: String? = null,
    val output: String? = null,
)
