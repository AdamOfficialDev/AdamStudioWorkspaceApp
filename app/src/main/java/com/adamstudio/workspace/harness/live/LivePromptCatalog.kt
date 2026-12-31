package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.domain.TemplateResourceLoader

/**
 * Single source of truth for Gemini Live Agent Harness system instructions.
 *
 * Loads prompt templates dynamically from `resources/templates/live/` with runtime
 * `{{USER_NAME}}`, `{{ASSISTANT_NAME}}`, `{{APP_NAME}}`, and live `{{TOOL_COUNT}}` computed
 * directly from [LiveToolRegistry.DESCRIPTORS] — zero hardcoded prompt blobs or static tool counts.
 */
object LivePromptCatalog {

    val DEFAULT_SYSTEM_INSTRUCTION: String
        get() = TemplateResourceLoader.load(
            "live/default_system_instruction.tpl",
            mapOf(
                "APP_NAME" to LiveConfigRegistry.appName,
                "USER_NAME" to LiveConfigRegistry.userName,
                "ASSISTANT_NAME" to LiveConfigRegistry.assistantName,
            ),
        ).trim()

    fun buildSystemInstruction(
        personaStyle: LivePersonaStyle,
        customInstruction: String = "",
        capabilitiesSummary: String = "",
        memoryPromptContext: String = "",
        workspaceTelemetryContext: String = "",
        interactionMode: LiveInteractionMode = LiveInteractionMode.OBROLAN,
        displayContext: String = "",
        isFullDuplexInteractions: Boolean = false,
    ): String {
        val user = LiveConfigRegistry.userName
        val assistant = LiveConfigRegistry.assistantName
        val app = LiveConfigRegistry.appName
        val toolCount = LiveToolRegistry.DESCRIPTORS.size.toString()

        val tokens = mapOf(
            "USER_NAME" to user,
            "USER_NAME_UPPER" to user.uppercase(),
            "ASSISTANT_NAME" to assistant,
            "APP_NAME" to app,
            "TOOL_COUNT" to toolCount,
        )

        val personaBlock = personaStyle.promptDirective.ifBlank {
            LivePersonaStyle.STANDARD.promptDirective
        }

        val autonomousHarnessBlock = TemplateResourceLoader
            .load("live/autonomous_harness.tpl", tokens)
            .trimIndent()

        val modeBlock = if (interactionMode == LiveInteractionMode.KENDALI) {
            TemplateResourceLoader.load("live/mode_kendali.tpl", tokens).trimIndent()
        } else {
            ""
        }

        val duplexBlock = if (isFullDuplexInteractions) {
            TemplateResourceLoader.load("live/duplex_sync_discipline.tpl", tokens).trimIndent()
        } else {
            ""
        }

        val cleanCaps = capabilitiesSummary.trim()
        val cleanMem = memoryPromptContext.trim()
        val cleanTelemetry = workspaceTelemetryContext.trim()
        val cleanDisplay = displayContext.trim()
        val cleanCustom = customInstruction.trim()
        return buildString {
            if (duplexBlock.isNotEmpty()) {
                append(duplexBlock)
                append("\n\n")
            }
            if (modeBlock.isNotEmpty()) {
                append(modeBlock)
                append("\n\n")
            }
            append(personaBlock)
            append("\n\n")
            append(autonomousHarnessBlock)
            if (cleanDisplay.isNotEmpty()) {
                append("\n\nACTIVE DISPLAY & COORDINATE CALIBRATION:\n")
                append(cleanDisplay)
            }
            if (cleanCaps.isNotEmpty()) {
                append("\n\nCURRENT LIVE CAPABILITIES & PERMISSIONS:\n")
                append(cleanCaps)
            }
            if (cleanTelemetry.isNotEmpty()) {
                append("\n\nACTIVE ${app.uppercase()} WORKSPACE TELEMETRY:\n")
                append(cleanTelemetry)
            }
            if (cleanMem.isNotEmpty()) {
                append("\n\n")
                append(cleanMem)
            }
            if (cleanCustom.isNotEmpty()) {
                append("\n\n${user.uppercase()}'S CUSTOM DIRECTIVE (highest stylistic/mission priority within device safety bounds):\n")
                append(cleanCustom)
            }
        }
    }
}
