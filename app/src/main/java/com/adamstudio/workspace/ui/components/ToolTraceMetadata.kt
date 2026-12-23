package com.adamstudio.workspace.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import java.util.Locale

internal enum class ToolTraceCategory {
    READ,
    EDIT,
    VERIFY,
    OTHER,
}

internal enum class ToolTraceFilter(val id: String, val label: String, val testTag: String) {
    ALL("all", "Semua", "tool_trace_filter_all"),
    EDIT("edit", "Edit", "tool_trace_filter_edit"),
    VERIFY("verify", "Verifikasi/VM", "tool_trace_filter_verify"),
    ERROR("error", "Error", "tool_trace_filter_error"),
}

internal data class ToolVisualMeta(
    val badge: String,
    val verb: String,
    val icon: ImageVector,
    val accent: Color,
    val category: ToolTraceCategory,
)

internal fun formatToolDuration(ms: Long): String = when {
    ms >= 60_000L -> {
        val mins = ms / 60_000L
        val secs = (ms % 60_000L) / 1_000L
        "${mins}m${secs}s"
    }
    ms >= 1_000L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
    else -> "${ms}ms"
}

@Composable
internal fun rememberToolVisualMeta(name: String): ToolVisualMeta {
    val colors = LocalStudioColors.current
    return remember(name, colors) {
        val lower = name.lowercase()
        when {
            lower.startsWith("mcp_") -> ToolVisualMeta(
                badge = "MCP",
                verb = "Menjalankan MCP",
                icon = Icons.Filled.AccountTree,
                accent = colors.emerald,
                category = ToolTraceCategory.OTHER,
            )
            lower.contains("e2e") -> ToolVisualMeta(
                badge = "E2E",
                verb = "Menguji E2E",
                icon = Icons.Filled.Verified,
                accent = colors.emerald,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("subagent") || lower.contains("delegate") -> ToolVisualMeta(
                badge = "SUB-AGENT",
                verb = "Mendelegasikan",
                icon = Icons.Filled.RocketLaunch,
                accent = colors.violet,
                category = ToolTraceCategory.OTHER,
            )
            lower.contains("sandbox_git") || lower == "git" -> ToolVisualMeta(
                badge = "GIT",
                verb = "Mengelola Git",
                icon = Icons.Filled.AccountTree,
                accent = colors.amber,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("db_inspect") || lower.contains("sqlite") -> ToolVisualMeta(
                badge = "SQLITE",
                verb = "Menginspeksi DB",
                icon = Icons.Filled.Search,
                accent = colors.primary,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("sandbox_env") -> ToolVisualMeta(
                badge = "ENV",
                verb = "Mengelola Env",
                icon = Icons.Filled.Edit,
                accent = colors.amber,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("install_packages") -> ToolVisualMeta(
                badge = "PKG",
                verb = "Memasang Paket",
                icon = Icons.Filled.Build,
                accent = colors.emerald,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("web_research") -> ToolVisualMeta(
                badge = "RISET WEB",
                verb = "Meriset Web",
                icon = Icons.Filled.Search,
                accent = colors.violet,
                category = ToolTraceCategory.READ,
            )
            lower.contains("patch") || lower.contains("replace") || lower.contains("edit") -> ToolVisualMeta(
                badge = "PATCH",
                verb = "Mem-patch",
                icon = Icons.Filled.AutoFixHigh,
                accent = colors.amber,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("write") || lower.contains("create") -> ToolVisualMeta(
                badge = "TULIS",
                verb = "Menulis",
                icon = Icons.Filled.Edit,
                accent = colors.emerald,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("read_logs") -> ToolVisualMeta(
                badge = "LOG VM",
                verb = "Membaca Log",
                icon = Icons.Filled.Terminal,
                accent = colors.primary,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("read") || lower.contains("get_file") -> ToolVisualMeta(
                badge = "BACA",
                verb = "Membaca",
                icon = Icons.Filled.Visibility,
                accent = colors.primary,
                category = ToolTraceCategory.READ,
            )
            lower.contains("locate") || lower.contains("list") -> ToolVisualMeta(
                badge = "LOKASI",
                verb = "Memindai",
                icon = Icons.Filled.FolderOpen,
                accent = colors.primary,
                category = ToolTraceCategory.READ,
            )
            lower.contains("trace") || lower.contains("search") -> ToolVisualMeta(
                badge = "TRACE",
                verb = "Melacak",
                icon = Icons.Filled.Search,
                accent = colors.violet,
                category = ToolTraceCategory.READ,
            )
            lower.contains("snapshot") || lower.contains("checkpoint") || lower.contains("rollback") || lower.contains("diff") -> ToolVisualMeta(
                badge = "SNAPSHOT",
                verb = "Mengelola Snapshot",
                icon = Icons.Filled.AutoFixHigh,
                accent = colors.amber,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("memory") -> ToolVisualMeta(
                badge = "MEMORI",
                verb = "Mengakses Memori",
                icon = Icons.Filled.Visibility,
                accent = colors.primary,
                category = ToolTraceCategory.READ,
            )
            lower.contains("init") || lower.contains("scaffold") -> ToolVisualMeta(
                badge = "SCAFFOLD",
                verb = "Inisialisasi",
                icon = Icons.Filled.AutoFixHigh,
                accent = colors.emerald,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("verify") || lower.contains("check") -> ToolVisualMeta(
                badge = "VERIFIKASI",
                verb = "Memverifikasi",
                icon = Icons.Filled.Verified,
                accent = colors.emerald,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("delete") || lower.contains("remove") -> ToolVisualMeta(
                badge = "HAPUS",
                verb = "Menghapus",
                icon = Icons.Filled.DeleteOutline,
                accent = colors.destructive,
                category = ToolTraceCategory.EDIT,
            )
            lower.contains("screenshot") || lower.contains("capture") -> ToolVisualMeta(
                badge = "VISUAL QA",
                verb = "Menangkap Layar",
                icon = Icons.Filled.PhotoCamera,
                accent = colors.violet,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("server") -> ToolVisualMeta(
                badge = "SERVER",
                verb = "Mengelola Server",
                icon = Icons.Filled.RocketLaunch,
                accent = colors.primary,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("sandbox") || lower.contains("daytona") || lower.contains("exec") -> ToolVisualMeta(
                badge = "VM",
                verb = "Eksekusi VM",
                icon = Icons.Filled.Terminal,
                accent = colors.primary,
                category = ToolTraceCategory.VERIFY,
            )
            lower.contains("plan") || lower.contains("task") || lower.contains("clarification") -> ToolVisualMeta(
                badge = "PLAN",
                verb = "Menyusun Plan",
                icon = Icons.Filled.RocketLaunch,
                accent = colors.violet,
                category = ToolTraceCategory.OTHER,
            )
            else -> ToolVisualMeta(
                badge = "TOOL",
                verb = "Menjalankan",
                icon = Icons.Filled.Build,
                accent = colors.emerald,
                category = ToolTraceCategory.OTHER,
            )
        }
    }
}
