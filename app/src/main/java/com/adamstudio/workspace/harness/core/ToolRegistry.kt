package com.adamstudio.workspace.harness.core

import com.adamstudio.workspace.harness.subagent.DelegateSubAgentTool
import com.adamstudio.workspace.harness.tools.CodeLocateTool
import com.adamstudio.workspace.harness.tools.CodeTraceFeatureTool
import com.adamstudio.workspace.harness.tools.EmergentAskClarificationTool
import com.adamstudio.workspace.harness.tools.EmergentPlanTool
import com.adamstudio.workspace.harness.tools.GenerateRemotionAudioTool
import com.adamstudio.workspace.harness.tools.GenerateWebAssetTool
import com.adamstudio.workspace.harness.tools.GitHubListFilesTool
import com.adamstudio.workspace.harness.tools.GitHubReadFileTool
import com.adamstudio.workspace.harness.tools.GitHubSearchCodeTool
import com.adamstudio.workspace.harness.tools.McpDynamicToolBridge
import com.adamstudio.workspace.harness.tools.McpSchemaAdapter
import com.adamstudio.workspace.harness.tools.McpToolBinding
import com.adamstudio.workspace.harness.tools.ProjectMemoryTool
import com.adamstudio.workspace.harness.tools.SandboxCaptureScreenshotTool
import com.adamstudio.workspace.harness.tools.SandboxCloneGithubTool
import com.adamstudio.workspace.harness.tools.SandboxDbInspectTool
import com.adamstudio.workspace.harness.tools.SandboxE2eVerifyTool
import com.adamstudio.workspace.harness.tools.SandboxEnvTool
import com.adamstudio.workspace.harness.tools.SandboxGitTool
import com.adamstudio.workspace.harness.tools.SandboxInstallPackagesTool
import com.adamstudio.workspace.harness.tools.SandboxReadLogsTool
import com.adamstudio.workspace.harness.tools.SandboxRenderRemotionTool
import com.adamstudio.workspace.harness.tools.SandboxRunCommandTool
import com.adamstudio.workspace.harness.tools.SandboxServerTool
import com.adamstudio.workspace.harness.tools.SandboxSyncVmTool
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
import com.adamstudio.workspace.harness.tools.WebResearchTool
import com.adamstudio.workspace.harness.tools.WorkspaceInitProjectTool
import com.adamstudio.workspace.harness.tools.WorkspacePatchFilesTool
import com.adamstudio.workspace.harness.tools.WorkspaceReadFilesTool
import com.adamstudio.workspace.harness.tools.WorkspaceSnapshotTool
import com.adamstudio.workspace.harness.tools.WorkspaceVerifyProjectTool
import com.adamstudio.workspace.harness.tools.WorkspaceWriteFilesTool
import org.json.JSONArray
import org.json.JSONObject

internal object HarnessToolRegistry {

    val allTools: List<HarnessTool> = listOf(
        // Code Intelligence
        CodeTraceFeatureTool,
        CodeLocateTool,
        WorkspaceReadFilesTool,
        // Emergent Plan & Clarification
        EmergentAskClarificationTool,
        EmergentPlanTool,
        // Workspace Scaffolding, Edits, Verify, Snapshots, Memory & Creative Assets
        WorkspaceInitProjectTool,
        WorkspaceWriteFilesTool,
        WorkspacePatchFilesTool,
        WorkspaceVerifyProjectTool,
        WorkspaceSnapshotTool,
        ProjectMemoryTool,
        GenerateWebAssetTool,
        GenerateRemotionAudioTool,
        // GitHub & Web Research
        GitHubListFilesTool,
        GitHubReadFileTool,
        GitHubSearchCodeTool,
        WebResearchTool,
        // Daytona VM & QA
        SandboxCloneGithubTool,
        SandboxRunCommandTool,
        SandboxServerTool,
        SandboxCaptureScreenshotTool,
        SandboxReadLogsTool,
        SandboxE2eVerifyTool,
        SandboxEnvTool,
        SandboxInstallPackagesTool,
        SandboxGitTool,
        SandboxDbInspectTool,
        SandboxSyncVmTool,
        SandboxRenderRemotionTool,
        SandboxVideoClipperTool,
        // Sub-Agent Specialist Delegation
        DelegateSubAgentTool,
    )

    private val toolByName: Map<String, HarnessTool> = buildMap {
        for (tool in allTools) {
            put(tool.name, tool)
            for (alias in tool.aliases) {
                put(alias, tool)
            }
        }
    }

    fun findTool(name: String): HarnessTool? = toolByName[name]

    fun buildDeclarations(caps: HarnessCapabilities): JSONArray = JSONArray().apply {
        for (tool in allTools) {
            if (tool.isExposed(caps)) {
                tool.declaration(caps)?.let { put(it) }
            }
        }
        for (binding in caps.mcpToolBindings) {
            put(McpSchemaAdapter.buildDeclaration(binding))
        }
    }

    fun summarizeArgs(
        name: String,
        args: JSONObject,
        mcpBindings: List<McpToolBinding> = emptyList(),
    ): String {
        findTool(name)?.let { return it.summarizeArgs(name, args) }
        McpDynamicToolBridge.findBinding(name, mcpBindings)?.let {
            return McpDynamicToolBridge.summarizeArgs(it, args)
        }
        return args.optString("path").ifBlank { args.optString("title") }.ifBlank { name }
    }

    fun isCacheableReadOnlyTool(toolName: String, args: JSONObject): Boolean =
        findTool(toolName)?.isCacheableReadOnly(toolName, args) ?: false

    fun isReadOnlyToolCall(
        toolName: String,
        args: JSONObject,
        mcpBindings: List<McpToolBinding> = emptyList(),
    ): Boolean {
        findTool(toolName)?.let { return it.isReadOnly(toolName, args) }
        return McpDynamicToolBridge.findBinding(toolName, mcpBindings)?.isReadOnly ?: false
    }

    fun isParallelizableReadOnlyToolCall(
        toolName: String,
        args: JSONObject,
        mcpBindings: List<McpToolBinding> = emptyList(),
    ): Boolean {
        findTool(toolName)?.let { return it.isParallelizable(toolName, args) }
        return McpDynamicToolBridge.findBinding(toolName, mcpBindings)?.isReadOnly ?: false
    }

    fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean =
        findTool(toolName)?.requiresFreshVmBeforeExecution(toolName, args) ?: toolName.startsWith("sandbox_")

    fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean =
        findTool(toolName)?.isDeferrableVmSync(toolName, args) ?: false

    suspend fun executeTool(
        name: String,
        args: JSONObject,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        findTool(name)?.let { return it.execute(name, args, ctx) }
        McpDynamicToolBridge.findBinding(name, ctx.mcpToolBindings)?.let { binding ->
            return McpDynamicToolBridge.execute(binding, args, ctx)
        }
        return AgentToolResult(false, JSONObject().put("error", "Tool tidak dikenal: $name"))
    }
}

private val defaultStubCapabilities = HarnessCapabilities(
    workspace = null,
    isEmergent = true,
    daytonaActive = true,
    githubProject = null,
    hasGitHubTools = true,
    hasLargeAttachment = true,
    isPureBackendTask = false,
    latestUserPrompt = "",
    extraPromptHint = "",
    isReanimate = true,
)

internal fun summarizeToolArgs(name: String, args: JSONObject): String =
    HarnessToolRegistry.summarizeArgs(name, args)

internal fun buildCodeIntelDeclarations(): List<JSONObject> = listOfNotNull(
    CodeTraceFeatureTool.declaration(defaultStubCapabilities),
    CodeLocateTool.declaration(defaultStubCapabilities),
    WorkspaceReadFilesTool.declaration(defaultStubCapabilities),
)

internal fun buildWorkspaceDeclarations(
    includeInit: Boolean = true,
    includeAssets: Boolean = true,
    includeRemotionAudio: Boolean = false,
): List<JSONObject> = buildList {
    add(EmergentAskClarificationTool.declaration(defaultStubCapabilities))
    add(EmergentPlanTool.declaration(defaultStubCapabilities))
    if (includeInit) add(WorkspaceInitProjectTool.declaration(defaultStubCapabilities))
    add(WorkspaceWriteFilesTool.declaration(defaultStubCapabilities))
    add(WorkspacePatchFilesTool.declaration(defaultStubCapabilities))
    add(WorkspaceVerifyProjectTool.declaration(defaultStubCapabilities))
    add(WorkspaceSnapshotTool.declaration(defaultStubCapabilities))
    add(ProjectMemoryTool.declaration(defaultStubCapabilities))
    if (includeAssets) add(GenerateWebAssetTool.declaration(defaultStubCapabilities))
    if (includeRemotionAudio) add(GenerateRemotionAudioTool.declaration(defaultStubCapabilities))
}

internal fun buildGitHubDeclarations(): List<JSONObject> = listOf(
    GitHubListFilesTool.declaration(defaultStubCapabilities),
    GitHubReadFileTool.declaration(defaultStubCapabilities),
    GitHubSearchCodeTool.declaration(defaultStubCapabilities),
)

internal fun buildDaytonaDeclarations(
    alreadyCloned: Boolean = false,
    includeGit: Boolean = true,
    includeDb: Boolean = true,
    includeSyncVm: Boolean = true,
    includeRemotionRender: Boolean = false,
): List<JSONObject> = buildList {
    if (!alreadyCloned) add(SandboxCloneGithubTool.declaration(defaultStubCapabilities))
    add(SandboxRunCommandTool.declaration(defaultStubCapabilities))
    add(SandboxServerTool.declaration(defaultStubCapabilities))
    add(SandboxCaptureScreenshotTool.declaration(defaultStubCapabilities))
    add(SandboxReadLogsTool.declaration(defaultStubCapabilities))
    add(SandboxE2eVerifyTool.declaration(defaultStubCapabilities))
    add(SandboxEnvTool.declaration(defaultStubCapabilities))
    add(SandboxInstallPackagesTool.declaration(defaultStubCapabilities))
    if (includeGit) add(SandboxGitTool.declaration(defaultStubCapabilities))
    if (includeDb) add(SandboxDbInspectTool.declaration(defaultStubCapabilities))
    if (includeSyncVm) add(SandboxSyncVmTool.declaration(defaultStubCapabilities))
    if (includeRemotionRender) add(SandboxRenderRemotionTool.declaration(defaultStubCapabilities))
}

internal fun buildWebResearchDeclarations(): List<JSONObject> = listOf(
    WebResearchTool.declaration(defaultStubCapabilities),
)

internal fun buildSubAgentDeclarations(): List<JSONObject> = listOf(
    DelegateSubAgentTool.declaration(defaultStubCapabilities),
)
