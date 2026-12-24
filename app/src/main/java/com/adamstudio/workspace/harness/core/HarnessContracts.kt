package com.adamstudio.workspace.harness.core

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.McpStreamableHttpClient
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.harness.tools.McpToolBinding
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

internal class HarnessRuntime(
    val keyPoolManager: KeyPoolCooldownManager,
    val gitHubClient: GitHubClient,
    val daytonaClient: DaytonaClient,
    val streamClient: OkHttpClient,
    val quickClient: OkHttpClient,
    val activeCalls: MutableSet<Call>,
    val mediaJson: MediaType = "application/json; charset=utf-8".toMediaType(),
    val uploadClient: OkHttpClient = streamClient.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(600, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build(),
    val mcpClient: McpStreamableHttpClient = McpStreamableHttpClient(activeCalls = activeCalls),
)

internal data class AgentMultimodalImage(
    val mimeType: String,
    val base64Data: String,
    val caption: String,
)

internal data class AgentToolResult(
    val ok: Boolean,
    val json: JSONObject,
    val multimodalImages: List<AgentMultimodalImage> = emptyList(),
)

internal data class FunctionCallItem(
    val name: String,
    val args: JSONObject,
)

internal data class SingleRoundResult(
    val ok: Boolean,
    val usedModel: String,
    val finishReason: String? = null,
    val functionCalls: List<FunctionCallItem> = emptyList(),
    val modelPartsJson: JSONArray = JSONArray(),
    val errorMessage: String? = null,
    val retryable: Boolean = false,
)

internal val LOCKED_REANIMATE_SHELL_PATHS: Set<String> = setOf(
    "src/app.tsx",
    "src/components/clipselectorpanel.tsx",
    "src/index.css",
    "src/main.tsx",
    "vite.config.ts",
    "index.html",
)

internal fun isLockedReanimateShellPath(rawPath: String): Boolean {
    val norm = rawPath.trim().replace('\\', '/').trimStart('/').lowercase()
    return norm in LOCKED_REANIMATE_SHELL_PATHS
}

private val reanimateShellEditActionRegex = Regex(
    """(?i)(?<!jangan\s)(?<!dilarang\s)(?<!tanpa\s)(?<!not\s)(?<!don't\s)\b(ubah|mengubah|edit|mengedit|ganti|mengganti|modifikasi|memodifikasi|rombak|merombak|perbaiki|memperbaiki|custom|customize|update|tambahkan|desain\s+ulang)\b[\s\S]{0,60}\b(web\s*player|player\s*ui|player\s*web|halaman\s*web|app\.tsx|src/app\.tsx|clipselectorpanel\.tsx|src/components/clipselectorpanel\.tsx|index\.css|src/index\.css|main\.tsx|src/main\.tsx|vite\.config(?:\.ts)?|index\.html|tampilan\s*player|kontrol\s*player|ui\s*player)\b""",
)
private val reanimateNegatedClausePrefixRegex = Regex(
    """(?i)\b(jangan|dilarang|tidak\s+perlu|gak\s+perlu|ga\s+perlu|usah|tanpa|skip|do\s+not|don't|never)\b(?:\s+\w+){0,2}\s*$""",
)

internal fun isReanimateShellOverrideRequested(prompt: String): Boolean {
    if (prompt.isBlank()) return false
    return reanimateShellEditActionRegex.findAll(prompt).any { match ->
        val prefix = prompt.substring(maxOf(0, match.range.first - 32), match.range.first)
        !reanimateNegatedClausePrefixRegex.containsMatchIn(prefix)
    }
}

internal data class HarnessCapabilities(
    val workspace: VirtualWorkspace?,
    val isEmergent: Boolean,
    val daytonaActive: Boolean,
    val githubProject: GitHubProjectContext?,
    val hasGitHubTools: Boolean,
    val hasLargeAttachment: Boolean,
    val isPureBackendTask: Boolean,
    val latestUserPrompt: String,
    val extraPromptHint: String = "",
    val isReanimate: Boolean = false,
    val isHarnessBuilder: Boolean = false,
    val harnessHasWebUi: Boolean = false,
    val allowReanimateShellOverride: Boolean = isReanimateShellOverrideRequested(latestUserPrompt),
    val touchedNonRemotionWebUi: Boolean = false,
    val hasVideoAttachment: Boolean = false,
    val mcpConnectors: List<McpConnectorConfig> = emptyList(),
    val mcpToolBindings: List<McpToolBinding> = emptyList(),
) {
    val hasWorkspaceNow: Boolean
        get() = workspace != null && (
            workspace.files.isNotEmpty() ||
                workspace.vmFileTree.isNotEmpty() ||
                !workspace.daytonaSandboxId.isNullOrBlank()
            )

    val hasCodeIntelNow: Boolean
        get() = isEmergent || hasGitHubTools || hasWorkspaceNow || hasLargeAttachment

    val effectivePrompt: String
        get() = if (extraPromptHint.isBlank()) latestUserPrompt else "$latestUserPrompt\n$extraPromptHint"

    val allKnownPaths: Set<String> by lazy {
        buildSet {
            workspace?.files?.keys?.let(::addAll)
            workspace?.vmFileTree?.let(::addAll)
            githubProject?.treePaths?.let(::addAll)
        }
    }
}

internal enum class SegmentKind {
    READ_PARALLEL,
    WORKER_PARALLEL,
    SEQUENTIAL,
}

internal data class HarnessToolContext(
    val runtime: HarnessRuntime,
    val workspace: VirtualWorkspace?,
    val githubProject: GitHubProjectContext?,
    val attachmentFiles: Map<String, String>,
    val mediaAttachments: List<Attachment> = emptyList(),
    val settings: AppSettings,
    val latestUserPrompt: String = "",
    val isResumeTurn: Boolean = false,
    val explicitResetRequested: Boolean = false,
    val qaComparisonGroupOverride: String? = null,
    val preferredModel: String = ModelCatalog.DEFAULT_MODEL_ID,
    val checkpointStore: WorkspaceCheckpointStore? = null,
    val vmBuildPassed: Boolean = false,
    val deferVmSync: Boolean = false,
    val isParallelWorker: Boolean = false,
    val builderMode: BuilderMode = BuilderMode.EMERGENT,
    val allowReanimateShellOverride: Boolean = isReanimateShellOverrideRequested(latestUserPrompt),
    val renderCacheDir: File? = null,
    val offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
    val onMediaFileGenerated: ((
        mimeType: String,
        filePath: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> String?)? = null,
    val onUsage: ((TokenUsage) -> Unit)? = null,
    val onWorkspaceUpdate: (VirtualWorkspace) -> Unit = {},
    val onClarification: (EmergentClarification) -> Unit = {},
    val onPlan: (EmergentPlan) -> Unit = {},
    val onScreenshotCaptured: (
        mimeType: String,
        base64Data: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
    ) -> Unit = { _, _, _, _, _, _ -> },
    val onScreenshotCapturedWithMeta: ((
        mimeType: String,
        base64Data: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
        qaRoute: String?,
        qaTarget: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> Unit)? = null,
    val onStatus: (String) -> Unit = {},
    val onToolEvent: ((ToolTraceItem) -> Unit)? = null,
    val mcpConnectors: List<McpConnectorConfig> = emptyList(),
    val mcpToolBindings: List<McpToolBinding> = emptyList(),
    val onRequestMcpApproval: (suspend (McpPendingApproval) -> Boolean)? = null,
)

internal interface HarnessTool {
    val name: String
    val aliases: Set<String> get() = emptySet()

    fun isExposed(caps: HarnessCapabilities): Boolean = false
    fun declaration(caps: HarnessCapabilities): JSONObject? = null
    fun isCacheableReadOnly(toolName: String, args: JSONObject): Boolean = false
    fun isReadOnly(toolName: String, args: JSONObject): Boolean = isCacheableReadOnly(toolName, args)
    fun isParallelizable(toolName: String, args: JSONObject): Boolean = isReadOnly(toolName, args)
    fun isMutating(toolName: String, args: JSONObject): Boolean = false
    fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = false
    fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean = false
    fun summarizeArgs(toolName: String, args: JSONObject): String = args.optString("path").ifBlank { toolName }
    suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult
}

internal val DEFAULT_MUTATING_TOOLS: Set<String> = setOf(
    "workspace_init_project",
    "workspace_write_file",
    "workspace_write_files",
    "workspace_patch_file",
    "workspace_patch_files",
    "workspace_delete_file",
    "workspace_rollback",
    "generate_web_asset",
    "generate_remotion_audio",
    "sandbox_clone_github",
    "sandbox_install_packages",
)

internal val DEFERRABLE_VM_SYNC_TOOLS: Set<String> = setOf(
    "workspace_write_file",
    "workspace_write_files",
    "workspace_patch_file",
    "workspace_patch_files",
    "workspace_delete_file",
    "generate_web_asset",
    "generate_remotion_audio",
    "project_memory",
    "project_memory_update",
)

internal fun toolDecl(name: String, desc: String, paramsJson: String): JSONObject =
    JSONObject()
        .put("name", name)
        .put("description", desc)
        .put("parameters", JSONObject(paramsJson))
