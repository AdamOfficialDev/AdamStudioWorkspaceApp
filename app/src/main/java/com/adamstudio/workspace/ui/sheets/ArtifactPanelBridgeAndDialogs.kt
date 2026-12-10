package com.adamstudio.workspace.ui.sheets

import android.os.Handler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import org.json.JSONObject

internal data class ArtifactConsoleEntry(
    val id: String,
    val level: String,
    val message: String,
)

internal enum class PreviewViewport(val label: String, val badge: String) {
    FULL("Full", "100% Responsive"),
    TABLET("Tablet", "768×1024"),
    MOBILE("375px", "375×812 Mobile"),
}

internal enum class ConsoleFilter(val label: String, val levelKey: String?) {
    ALL("Semua", null),
    LOG("Log", "log"),
    WARN("Warn", "warn"),
    ERROR("Error", "error"),
}

internal fun dispatchArtifactBridgeMessage(
    raw: String,
    mainHandler: Handler,
    onConsole: (String, String) -> Unit,
    onError: (String) -> Unit,
    onElementSelected: (VisualTarget) -> Unit,
) {
    runCatching {
        val obj = JSONObject(raw)
        val type = obj.optString("type")
        val payload = obj.optJSONObject("payload") ?: JSONObject()
        mainHandler.post {
            when (type) {
                "console" -> {
                    val level = payload.optString("level", "log")
                    val msg = payload.optString("message", "")
                    onConsole(level, msg)
                }
                "error" -> {
                    val msg = payload.optString("message", "Runtime error")
                    onError(msg)
                }
                "element-selected" -> {
                    onElementSelected(
                        VisualTarget(
                            id = StudioFormatUtils.generateId(),
                            tagName = payload.optString("tagName", "element"),
                            selector = payload.optString("selector", "element"),
                            textSnippet = payload.optString("textSnippet", ""),
                            outerHtml = payload.optString("outerHtml", ""),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtifactIterateDialog(
    activeArtifact: ArtifactItem,
    iteratePrompt: String,
    onIteratePromptChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onApply: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val presets = listOf(
        "Buat lebih modern, elegan, dan responsif di mobile",
        "Tambahkan animasi & micro-interaction yang halus",
        "Perbaiki kontras warna, tipografi, dan spacing",
        "Tambahkan fitur interaktif baru & validasi input",
    )
    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 480.dp,
        maxHeight = 520.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.AutoFixHigh,
            title = "Iterasi Artifact dengan AI",
            subtitle = "Jelaskan peningkatan atau perubahan yang ingin diterapkan pada ${activeArtifact.title}.",
            accent = colors.primary,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StudioInputField(
                value = iteratePrompt,
                onValueChange = onIteratePromptChange,
                label = "Instruksi Peningkatan",
                placeholder = "Contoh: Ubah layout kartu jadi grid responsif dan tambah dark/light switcher…",
                leadingIcon = Icons.Filled.AutoFixHigh,
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                accent = colors.primary,
            )

            Text(
                text = "Saran Cepat",
                style = MaterialTheme.typography.labelSmall,
                color = colors.mutedForeground,
                fontWeight = FontWeight.SemiBold,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                presets.forEach { preset ->
                    StudioInteractiveSurface(
                        onClick = { onIteratePromptChange(preset) },
                        shape = RoundedCornerShape(10.dp),
                        color = colors.secondary.copy(alpha = 0.7f),
                        borderColor = colors.border,
                        pressedScale = 0.98f,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = preset,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StudioSecondaryButton(
                    text = "Batal",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                StudioPrimaryButton(
                    text = "Terapkan AI",
                    icon = Icons.Filled.AutoFixHigh,
                    enabled = iteratePrompt.isNotBlank(),
                    accent = colors.primary,
                    onClick = { onApply(iteratePrompt.trim()) },
                    modifier = Modifier.weight(1.3f),
                )
            }
        }
    }
}
