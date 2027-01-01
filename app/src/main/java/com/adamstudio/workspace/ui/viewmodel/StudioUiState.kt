package com.adamstudio.workspace.ui.viewmodel

import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.SidebarDateBucket
import com.adamstudio.workspace.domain.SidebarFilter

data class SessionComposerState(
    val draft: String = "",
    val previousDraftBeforeEnhance: String? = null,
    val isEnhancingPrompt: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val visualTarget: VisualTarget? = null,
    val builderMode: BuilderMode = BuilderMode.CHAT,
)

data class GalleryImageItem(
    val id: String,
    val dataBase64: String,
    val mimeType: String,
    val title: String,
    val subtitle: String? = null,
    val badgeLabel: String? = null,
    val viewportLabel: String? = null,
    val filePath: String? = null,
    val sizeBytes: Long? = null,
    val attachment: Attachment? = null,
)

sealed interface StudioDialog {
    data object ModelSelector : StudioDialog
    data class Settings(val initialTab: Int = 0) : StudioDialog
    data object ContextManager : StudioDialog
    data object GitHubConnector : StudioDialog
    data object Connectors : StudioDialog
    data object GitHubPush : StudioDialog
    data object ImportChat : StudioDialog
    data object Bookmarks : StudioDialog
    data object CommandPalette : StudioDialog
    data object Shortcuts : StudioDialog
    data object UniversalTracker : StudioDialog
    data class ImagePreview(
        val dataBase64: String,
        val mimeType: String,
        val title: String,
        val filePath: String? = null,
        val galleryItems: List<GalleryImageItem> = emptyList(),
        val initialIndex: Int = 0,
        val canSaveToWorkspace: Boolean = false,
        val attachment: Attachment? = null,
    ) : StudioDialog
    data class PdfPreview(
        val dataBase64: String,
        val title: String,
        val filePath: String? = null,
    ) : StudioDialog
    data class MediaPreview(
        val dataBase64: String,
        val mimeType: String,
        val title: String,
        val filePath: String? = null,
        val isVideo: Boolean = false,
    ) : StudioDialog
}

data class TerminalEntry(
    val id: String,
    val kind: String, // system | info | running | success | error
    val command: String? = null,
    val output: String,
    val timestamp: Long = System.currentTimeMillis(),
    val durationMs: Long? = null,
    val exitCode: Int? = null,
    val cwd: String? = null,
)

data class SidebarGroup(
    val bucket: SidebarDateBucket,
    val items: List<Conversation>,
)

data class ContextTelemetry(
    val tokenEstimate: Int = 0,
    val contextLimit: Int = 1_000_000,
    val usagePct: Int = 0,
    val isOverFreeTier: Boolean = false,
    val modeLabel: String = "Full History",
    val isCompacted: Boolean = false,
)

data class WorkspaceTelemetrySummary(
    val totalSessions: Int = 0,
    val totalMessages: Int = 0,
    val totalTokens: Int = 0,
    val totalCostUsd: Double = 0.0,
    val pinnedCount: Int = 0,
    val emergentCount: Int = 0,
    val reanimateCount: Int = 0,
    val harnessCount: Int = 0,
    val githubCount: Int = 0,
    val canvasCount: Int = 0,
)

fun VirtualWorkspace?.fileCount(): Int = this?.files?.size ?: 0
fun Conversation?.effectiveMode(fallback: BuilderMode): BuilderMode = this?.builderMode ?: fallback
