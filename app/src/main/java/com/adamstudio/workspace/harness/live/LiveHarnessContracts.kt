package com.adamstudio.workspace.harness.live

import android.content.Context
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Execution class for Live Agent Harness tools so orchestrator guards, settle delays,
 * auto-recovery, and post-action observation apply consistently by category.
 */
enum class LiveToolKind {
    /** Read-only screen tree observation (`observe_screen`). */
    OBSERVE,

    /** Mutates the active app UI (tap, long_press, double_tap, swipe, drag, type, press_key, global_action). */
    UI_MUTATION,

    /** Launches or switches top-level Android app, URL, or system settings screen. */
    APP_SWITCH,

    /** Read-only device telemetry or app catalog query (`list_apps`, `get_device_state`). */
    SYSTEM_QUERY,

    /** Hardware/system utility mutation (`media_control`, `adjust_volume`, `set_flashlight`, `clipboard_action`, etc.). */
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
 * Runtime dependencies injected into [LiveHarnessOrchestrator] so every tool path
 * remains cleanly testable without requiring a live Android Accessibility daemon.
 */
data class LiveHarnessRuntime(
    val context: Context?,
    val accessibilityProvider: () -> LiveDeviceControlService?,
    val settleDelayFn: suspend (Long) -> Unit,
    val requestImmediateFrame: () -> Unit,
    val snapshotProvider: ((Int) -> JSONObject?)? = null,
    val foregroundPackageProvider: (() -> String)? = null,
    val launcherPackagesProvider: (() -> Set<String>)? = null,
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
