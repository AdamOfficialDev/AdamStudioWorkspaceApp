package com.adamstudio.workspace.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class TrackerLevel(val label: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERROR"),
    FATAL("FATAL"),
}

@Serializable
enum class TrackerFeature(val label: String) {
    APP("App"),
    LIVE("Live"),
    CHAT("Chat"),
    KEYPOOL("KeyPool"),
    DAYTONA("Daytona"),
    HOSTING("Hosting"),
    FLEET("Fleet"),
    MCP("MCP"),
    GIT("Git"),
    MEDIA("Media"),
    ARTIFACT("Artifact"),
    NETWORK("HTTP"),
}

@Serializable
data class TrackerEvent(
    val id: String = "",
    val timestampMs: Long = 0L,
    val sessionId: String = "",
    val level: TrackerLevel = TrackerLevel.INFO,
    val feature: TrackerFeature = TrackerFeature.APP,
    val event: String = "",
    val message: String = "",
    val durationMs: Long? = null,
    val httpStatus: Int? = null,
    val details: Map<String, String> = emptyMap(),
    val stackTrace: String? = null,
    val rawPreview: String? = null,
    val requestId: String? = null,
)

@Serializable
data class TrackerEnvironmentHeader(
    val appName: String = "Adam Studio",
    val packageName: String = "",
    val versionName: String = "",
    val versionCode: Long = 0L,
    val androidRelease: String = "",
    val sdkInt: Int = 0,
    val deviceModel: String = "",
    val accessibilityEnabled: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val recordAudioGranted: Boolean = false,
    val postNotificationsGranted: Boolean = false,
    val generatedAtMs: Long = 0L,
)

@Serializable
data class TrackerLastCrash(
    val timestampMs: Long = 0L,
    val threadName: String = "",
    val exceptionClass: String = "",
    val message: String = "",
    val stackTrace: String = "",
    val recentEvents: List<TrackerEvent> = emptyList(),
)

@Serializable
data class TrackerMetaState(
    val unreadIssueCount: Int = 0,
    val hasUnviewedCrash: Boolean = false,
    val droppedEventsCount: Long = 0L,
    val lastProcessedExitTimestampMs: Long = 0L,
)

@Serializable
data class TrackerSummary(
    val totalEvents: Int = 0,
    val infoCount: Int = 0,
    val warnCount: Int = 0,
    val errorCount: Int = 0,
    val fatalCount: Int = 0,
    val unknownEventCount: Int = 0,
    val unreadIssueCount: Int = 0,
    val droppedEventsCount: Long = 0L,
    val byFeature: Map<String, Int> = emptyMap(),
)

@Serializable
data class TrackerReport(
    val schemaVersion: Int = 1,
    val environment: TrackerEnvironmentHeader = TrackerEnvironmentHeader(),
    val summary: TrackerSummary = TrackerSummary(),
    val lastCrash: TrackerLastCrash? = null,
    val events: List<TrackerEvent> = emptyList(),
)

data class TrackerSnapshot(
    val events: List<TrackerEvent> = emptyList(),
    val summary: TrackerSummary = TrackerSummary(),
    val lastCrash: TrackerLastCrash? = null,
    val diskSizeBytes: Long = 0L,
    val hasUnviewedCrash: Boolean = false,
)
