package com.adamstudio.workspace.harness.live

import android.content.Context
import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveWorkspaceDelegate
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlService
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Execution class for Live Agent Harness tools so orchestrator guards, settle delays,
 * auto-recovery, and post-action observation apply consistently by category.
 */
enum class LiveToolKind {
    /** Read-only screen tree observation (`observe_screen`, `extract_screen_digest`). */
    OBSERVE,

    /** Mutates the active app UI (tap, long_press, double_tap, swipe, drag, type, press_key, global_action, delegate_ui_mission). */
    UI_MUTATION,

    /** Launches or switches top-level Android app, URL, maps navigation, or system panel/settings screen. */
    APP_SWITCH,

    /** Read-only device telemetry, personal sense, or web research query. */
    SYSTEM_QUERY,

    /** Hardware/system utility, memory/routine, or Adam Studio workspace mutation. */
    SYSTEM_MUTATION,

    /** Explicit bounded wait (`wait_ms`). */
    WAIT,
}

/**
 * Describes a single tool parameter schema exported directly to Gemini Live `setup.tools`.
 */
data class LiveToolParamSpec(
    val name: String,
    val type: String, // "STRING" | "INTEGER" | "NUMBER" | "BOOLEAN"
    val description: String,
    val required: Boolean = false,
)

/**
 * Descriptor registered inside [LiveToolRegistry] — single source of truth shared between
 * `GeminiLiveProtocol.buildDeviceControlToolsJson()` and [LiveHarnessOrchestrator].
 */
data class LiveToolDescriptor(
    val name: String,
    val kind: LiveToolKind,
    val description: String,
    val params: List<LiveToolParamSpec> = emptyList(),
    val aliases: Set<String> = emptySet(),
    val settleDelayMs: Long = 0L,
) {
    fun toFunctionDeclarationJson(): JSONObject {
        val props = JSONObject()
        val requiredArr = JSONArray()
        for (p in params) {
            props.put(
                p.name,
                JSONObject()
                    .put("type", p.type)
                    .put("description", p.description),
            )
            if (p.required) requiredArr.put(p.name)
        }
        val parametersObj = JSONObject()
            .put("type", "OBJECT")
            .put("properties", props)
        if (requiredArr.length() > 0) {
            parametersObj.put("required", requiredArr)
        }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("parameters", parametersObj)
    }
}

/**
 * Snapshot of live feature toggles evaluated at runtime by J.A.R.V.I.S. tools & privacy guards.
 */
data class LiveToggleSnapshot(
    val memoryEnabled: Boolean = true,
    val notificationAccessEnabled: Boolean = true,
    val proactiveNotifAlerts: Boolean = false,
    val confirmSensitiveActions: Boolean = true,
    val workspaceBridgeEnabled: Boolean = true,
    val cameraLookEnabled: Boolean = true,
    val personalSensesEnabled: Boolean = true,
)

/**
 * Runtime dependencies injected into [LiveHarnessOrchestrator] so every tool path
 * remains cleanly testable without requiring a live Android Accessibility daemon.
 */
internal data class LiveHarnessRuntime(
    val context: Context?,
    val accessibilityProvider: () -> LiveDeviceControlService?,
    val settleDelayFn: suspend (Long) -> Unit,
    val requestImmediateFrame: () -> Unit,
    val snapshotProvider: ((Int) -> JSONObject?)? = null,
    val foregroundPackageProvider: (() -> String)? = null,
    val launcherPackagesProvider: (() -> Set<String>)? = null,
    val watchRuleEngine: LiveWatchRuleEngine? = null,
    val onWatchRulesChanged: (() -> Unit)? = null,
    val memoryStore: JarvisMemoryStore? = null,
    val onMemoryStoreChanged: (() -> Unit)? = null,
    val workspaceDelegate: LiveWorkspaceDelegate? = null,
    val workspaceDelegateProvider: (() -> LiveWorkspaceDelegate?)? = null,
    val harnessRuntimeProvider: (() -> HarnessRuntime?)? = null,
    val settingsProvider: (() -> AppSettings)? = null,
    val liveSettingsSnapshotProvider: (() -> LiveToggleSnapshot)? = null,
    val uiPlanner: (suspend (String) -> Result<String>)? = null,
    val uiPlannerWithImage: (suspend (prompt: String, frameJpeg: ByteArray?) -> Result<String>)? = null,
    val latestFrameJpegProvider: (suspend () -> ByteArray?)? = null,
    val retryHighResFrameProvider: (suspend (maxEdgePx: Int) -> ByteArray?)? = null,
    val freshFrameProvider: (suspend (afterSeq: Long, timeoutMs: Long, maxEdgePx: Int, jpegQuality: Int) -> ByteArray?)? = null,
    val frameSeqProvider: (() -> Long)? = null,
    val frameChangeTokenProvider: (() -> Long)? = null,
    val onUiMissionProgress: ((String) -> Unit)? = null,
    val webResearchExecutor: (suspend (action: String, queryOrUrl: String, maxChars: Int, offsetChars: Int) -> AgentToolResult)? = null,
    val isInsideRoutineExecution: Boolean = false,
    val activeUserUtteranceProvider: (() -> String)? = null,
    val navigationMemory: LiveNavigationMemory? = null,
    val httpClient: OkHttpClient? = null,
)

/**
 * Rich execution outcome returned by [LiveHarnessOrchestrator], preserving backward
 * compatibility with [LiveActionExecutionResult] while adding diagnostic recovery info.
 */
data class LiveHarnessStepOutcome(
    val result: LiveActionExecutionResult,
    val retried: Boolean = false,
    val recoveryNote: String? = null,
)
