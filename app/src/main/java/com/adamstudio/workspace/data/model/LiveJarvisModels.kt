package com.adamstudio.workspace.data.model

import kotlinx.serialization.Serializable
import org.json.JSONObject

/**
 * Persistent long-term memory entry saved by J.A.R.V.I.S. across Live sessions.
 */
@Serializable
data class JarvisMemoryEntry(
    val id: String,
    val key: String,
    val value: String,
    val category: String = "general",
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Single action step inside a saved multi-step J.A.R.V.I.S. routine.
 */
@Serializable
data class JarvisRoutineStep(
    val tool: String,
    val argsJson: String = "{}",
)

/**
 * Reusable user-defined or J.A.R.V.I.S.-authored device automation routine.
 */
@Serializable
data class JarvisRoutine(
    val id: String,
    val name: String,
    val description: String = "",
    val steps: List<JarvisRoutineStep> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Persisted payload backing [com.adamstudio.workspace.data.local.JarvisMemoryStore].
 */
@Serializable
data class JarvisMemorySnapshot(
    val memories: List<JarvisMemoryEntry> = emptyList(),
    val routines: List<JarvisRoutine> = emptyList(),
)

/**
 * Snapshot of an Android status-bar notification observed by Comms Sentinel.
 */
data class LiveNotificationSnapshot(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val subText: String = "",
    val category: String = "",
    val postedAt: Long = System.currentTimeMillis(),
    val isOngoing: Boolean = false,
    val canReply: Boolean = false,
    val isClearable: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", key)
        .put("packageName", packageName)
        .put("appLabel", appLabel)
        .put("title", title)
        .put("text", text)
        .put("subText", subText)
        .put("category", category)
        .put("postedAt", postedAt)
        .put("isOngoing", isOngoing)
        .put("canReply", canReply)
        .put("isClearable", isClearable)
}

/**
 * Live permission & special-access readiness surfaced to Live Settings UI and J.A.R.V.I.S. prompt.
 */
data class LiveCapabilitiesStatus(
    val notificationListenerGranted: Boolean = false,
    val notificationListenerDisconnected: Boolean = false,
    val contactsGranted: Boolean = false,
    val calendarGranted: Boolean = false,
    val locationGranted: Boolean = false,
    val cameraGranted: Boolean = false,
    val dndPolicyGranted: Boolean = false,
    val writeSettingsGranted: Boolean = false,
)

/**
 * Clean isolation contract allowing Live J.A.R.V.I.S. (`workspace_architect`) to inspect or
 * drive Adam Studio projects without coupling directly to Chat/Emergent/Reanimate internals.
 */
interface LiveWorkspaceDelegate {
    fun getWorkspaceStatusJson(): JSONObject
    fun listProjectsJson(query: String, limit: Int): JSONObject
    fun openProject(projectQuery: String): JSONObject
    fun inspectProjectFilesJson(projectQuery: String, prefix: String): JSONObject
    fun readProjectFileJson(projectQuery: String, filePath: String, startLine: Int?, endLine: Int?): JSONObject
    fun searchProjectCodeJson(projectQuery: String, searchQuery: String): JSONObject
    suspend fun createProject(
        title: String,
        builderModeRaw: String,
        initialPrompt: String,
        autoStart: Boolean,
    ): JSONObject
    suspend fun sendTaskToProject(
        projectQuery: String,
        prompt: String,
        openSheet: Boolean,
    ): JSONObject
    suspend fun createCheckpoint(projectQuery: String, label: String): JSONObject
    suspend fun listCheckpointsJson(projectQuery: String): JSONObject
}
