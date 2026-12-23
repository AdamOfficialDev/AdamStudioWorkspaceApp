package com.adamstudio.workspace.ui.dialogs

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.McpAuthHeaderType
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpConnectorPresets
import com.adamstudio.workspace.data.model.McpConnectorTestResult
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.launch

@Composable
internal fun ConnectorEditorSection(
    initialDraft: McpConnectorConfig,
    isEditingExisting: Boolean,
    isTesting: Boolean,
    onTestAndDiscover: suspend (McpConnectorConfig) -> McpConnectorTestResult,
    onSave: (McpConnectorConfig) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var draft by remember(initialDraft.id, initialDraft.updatedAt) { mutableStateOf(initialDraft) }
    var revealSecret by remember { mutableStateOf(false) }
    var lastTestResult by remember(initialDraft.id) { mutableStateOf<McpConnectorTestResult?>(null) }

    val selectedPreset = remember(draft.presetId) { McpConnectorPresets.byId(draft.presetId) }
    val canSubmit = draft.name.trim().isNotBlank() && draft.url.trim().isNotBlank()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Preset Selector
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "SUMBER KONEKTOR",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                color = colors.mutedForeground,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                McpConnectorPresets.ALL.forEach { preset ->
                    val selected = draft.presetId == preset.id
                    val chipAccent = if (preset.id == McpConnectorPresets.PRESET_COMPOSIO) colors.emerald else colors.primary
                    StudioInteractiveSurface(
                        onClick = {
                            draft = draft.copy(
                                presetId = preset.id,
                                name = if (!isEditingExisting || draft.name.isBlank()) preset.label else draft.name,
                                url = if (preset.defaultUrl.isNotBlank()) preset.defaultUrl else draft.url,
                                authHeaderType = preset.defaultAuthType,
                            )
                            lastTestResult = null
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) chipAccent.copy(alpha = 0.16f) else colors.cardElevated,
                        borderColor = if (selected) chipAccent.copy(alpha = 0.6f) else colors.border,
                        modifier = Modifier.testTag("connector_preset_${preset.id}"),
                    ) {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) chipAccent else colors.foreground,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            Text(
                text = selectedPreset.setupHint,
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
            )
        }

        StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StudioInputField(
                    value = draft.name,
                    onValueChange = { draft = draft.copy(name = it) },
                    label = "Nama Konektor",
                    placeholder = "Misal: Composio Workspace",
                    leadingIcon = Icons.Filled.Extension,
                    singleLine = true,
                    accent = colors.primary,
                    modifier = Modifier.testTag("connector_name_input"),
                )

                StudioInputField(
                    value = draft.url,
                    onValueChange = {
                        draft = draft.copy(url = it)
                        lastTestResult = null
                    },
                    label = "Remote MCP Endpoint URL",
                    placeholder = "https://connect.composio.dev/mcp",
                    leadingIcon = Icons.Filled.Language,
                    singleLine = true,
                    monospace = true,
                    accent = colors.primary,
                    modifier = Modifier.testTag("connector_url_input"),
                )

                // Auth Header selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "HEADER AUTENTIKASI",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        McpAuthHeaderType.entries.forEach { authType ->
                            val selected = draft.authHeaderType == authType
                            StudioInteractiveSurface(
                                onClick = {
                                    draft = draft.copy(authHeaderType = authType)
                                    lastTestResult = null
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.background,
                                borderColor = if (selected) colors.primary.copy(alpha = 0.55f) else colors.border,
                                modifier = Modifier.testTag("connector_auth_${authType.id}"),
                            ) {
                                Text(
                                    text = authType.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) colors.primary else colors.foreground,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = draft.authHeaderType == McpAuthHeaderType.CUSTOM_HEADER) {
                    StudioInputField(
                        value = draft.customHeaderName,
                        onValueChange = {
                            draft = draft.copy(customHeaderName = it)
                            lastTestResult = null
                        },
                        label = "Nama Custom Header",
                        placeholder = "Misal: x-tenant-key",
                        leadingIcon = Icons.Filled.VpnKey,
                        singleLine = true,
                        monospace = true,
                        accent = colors.primary,
                        modifier = Modifier.testTag("connector_custom_header_input"),
                    )
                }

                AnimatedVisibility(visible = draft.authHeaderType != McpAuthHeaderType.NONE) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StudioInputField(
                            value = draft.apiKey,
                            onValueChange = {
                                draft = draft.copy(apiKey = it)
                                lastTestResult = null
                            },
                            label = "API Key / Token",
                            placeholder = selectedPreset.apiKeyHint,
                            leadingIcon = Icons.Filled.VpnKey,
                            singleLine = true,
                            monospace = true,
                            accent = colors.emerald,
                            visualTransformation = if (revealSecret) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.testTag("connector_apikey_input"),
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { revealSecret = !revealSecret },
                                        modifier = Modifier.testTag("connector_toggle_secret"),
                                    ) {
                                        Icon(
                                            imageVector = if (revealSecret) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = if (revealSecret) "Sembunyikan key" else "Tampilkan key",
                                            tint = colors.mutedForeground,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            val clipped = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                            if (clipped.isNotBlank()) {
                                                draft = draft.copy(apiKey = clipped)
                                                lastTestResult = null
                                            }
                                        },
                                        modifier = Modifier.testTag("connector_paste_key"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ContentPaste,
                                            contentDescription = "Tempel API Key dari clipboard",
                                            tint = colors.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            },
                        )
                        Text(
                            text = "Disimpan terenkripsi secara lokal di perangkat ini.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }
        }

        StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StudioPremiumSwitchRow(
                    title = "Konfirmasi Aksi Tulis",
                    subtitle = "Minta izin sebelum AI mengirim email, mengubah spreadsheet, atau menjalankan aksi mutasi.",
                    checked = draft.confirmWriteActions,
                    onCheckedChange = { draft = draft.copy(confirmWriteActions = it) },
                    accent = colors.amber,
                    modifier = Modifier.testTag("connector_confirm_write_switch"),
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "BATAS TOOL AKTIF PER KONEKTOR (HEMAT TOKEN)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(12, 24, 48, McpConnectorConfig.MAX_EXPOSED_TOOLS).forEach { cap ->
                            val selected = draft.maxExposedTools == cap
                            StudioInteractiveSurface(
                                onClick = { draft = draft.copy(maxExposedTools = cap) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) colors.emerald.copy(alpha = 0.16f) else colors.background,
                                borderColor = if (selected) colors.emerald.copy(alpha = 0.55f) else colors.border,
                                modifier = Modifier.testTag("connector_cap_$cap"),
                            ) {
                                Text(
                                    text = "$cap tools",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) colors.emerald else colors.foreground,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Test connection feedback banner
        lastTestResult?.let { res ->
            val ok = res.ok
            val bannerColor = if (ok) colors.emerald else colors.destructive
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = bannerColor.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.42f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = bannerColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (ok) {
                                "Terhubung (${res.tools.size} tool terdeteksi)"
                            } else {
                                "Tes koneksi gagal"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = bannerColor,
                        )
                        val detail = if (ok) {
                            listOfNotNull(
                                res.serverName.takeIf { it.isNotBlank() }?.let { "Server: $it" },
                                res.protocolVersion.takeIf { it.isNotBlank() }?.let { "MCP $it" },
                            ).joinToString(" · ")
                        } else {
                            res.errorMessage.orEmpty()
                        }
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.foreground,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        StudioSecondaryButton(
            text = if (isTesting) "Menghubungkan & mendeteksi tools…" else "Tes Koneksi & Deteksi Tools",
            icon = if (isTesting) null else Icons.Filled.Refresh,
            enabled = !isTesting && draft.url.trim().isNotBlank(),
            onClick = {
                scope.launch {
                    val res = onTestAndDiscover(draft)
                    lastTestResult = res
                    if (res.ok) {
                        draft = draft.copy(
                            lastConnectedAt = System.currentTimeMillis(),
                            lastServerName = res.serverName,
                            lastProtocolVersion = res.protocolVersion,
                            lastError = null,
                            discoveredTools = res.tools,
                        )
                    } else {
                        draft = draft.copy(lastError = res.errorMessage)
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("connector_test_button"),
        )

        if (isTesting) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colors.primary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StudioSecondaryButton(
                text = "Kembali",
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            StudioPrimaryButton(
                text = if (isEditingExisting) "Simpan Perubahan" else "Simpan Konektor",
                icon = Icons.Filled.Save,
                enabled = canSubmit && !isTesting,
                accent = colors.emerald,
                onClick = { onSave(draft) },
                modifier = Modifier
                    .weight(1.4f)
                    .testTag("connector_save_button"),
            )
        }
    }
}
