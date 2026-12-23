package com.adamstudio.workspace.ui.dialogs

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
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
        // Section 1: Preset Selector (responsive cards)
        StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "SUMBER KONEKTOR",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = colors.mutedForeground,
                )

                StudioBalancedGrid(
                    items = McpConnectorPresets.ALL,
                    columns = 3,
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 8.dp,
                ) { preset ->
                    val selected = draft.presetId == preset.id
                    val chipAccent = when (preset.id) {
                        McpConnectorPresets.PRESET_COMPOSIO -> colors.emerald
                        McpConnectorPresets.PRESET_ZAPIER -> colors.amber
                        else -> colors.primary
                    }
                    val presetIcon = when (preset.id) {
                        McpConnectorPresets.PRESET_COMPOSIO -> Icons.Filled.Hub
                        McpConnectorPresets.PRESET_ZAPIER -> Icons.Filled.Bolt
                        else -> Icons.Filled.Extension
                    }
                    val compactPresetLabel = when (preset.id) {
                        McpConnectorPresets.PRESET_COMPOSIO -> "Composio"
                        McpConnectorPresets.PRESET_ZAPIER -> "Zapier"
                        else -> "Custom"
                    }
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
                        color = if (selected) chipAccent.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.72f),
                        borderColor = if (selected) chipAccent.copy(alpha = 0.65f) else colors.border,
                        borderWidth = if (selected) 1.5.dp else 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("connector_preset_${preset.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(
                                imageVector = presetIcon,
                                contentDescription = null,
                                tint = if (selected) chipAccent else colors.mutedForeground,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = compactPresetLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) chipAccent else colors.foreground,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = colors.primary.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.2f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(15.dp).padding(top = 1.dp),
                        )
                        Text(
                            text = selectedPreset.setupHint,
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = colors.foreground.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        // Section 2: Endpoint & Auth Credentials
        StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "ENDPOINT & AUTENTIKASI",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = colors.mutedForeground,
                )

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

                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = "HEADER AUTENTIKASI",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    val authKeyRow = listOf(McpAuthHeaderType.X_API_KEY, McpAuthHeaderType.X_CONSUMER_API_KEY)
                    val authModeRow = listOf(McpAuthHeaderType.BEARER, McpAuthHeaderType.CUSTOM_HEADER, McpAuthHeaderType.NONE)
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf(authKeyRow, authModeRow).forEach { rowTypes ->
                            StudioBalancedGrid(
                                items = rowTypes,
                                columns = rowTypes.size,
                                horizontalSpacing = 7.dp,
                                verticalSpacing = 7.dp,
                            ) { authType ->
                                val selected = draft.authHeaderType == authType
                                val compactLabel = when (authType) {
                                    McpAuthHeaderType.BEARER -> "Bearer"
                                    McpAuthHeaderType.CUSTOM_HEADER -> "Custom"
                                    McpAuthHeaderType.NONE -> "No Auth"
                                    else -> authType.label
                                }
                                StudioInteractiveSurface(
                                    onClick = {
                                        draft = draft.copy(authHeaderType = authType)
                                        lastTestResult = null
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.7f),
                                    borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("connector_auth_${authType.id}"),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = compactLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = if (authType == McpAuthHeaderType.X_API_KEY || authType == McpAuthHeaderType.X_CONSUMER_API_KEY) {
                                                JetBrainsMonoFontFamily
                                            } else {
                                                MaterialTheme.typography.labelSmall.fontFamily
                                            },
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) colors.primary else colors.foreground,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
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
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = colors.emerald,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "Terenkripsi AES-256-GCM (Android Keystore) secara lokal.",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 11.sp,
                                color = colors.mutedForeground,
                            )
                        }
                    }
                }
            }
        }

        // Section 3: Security & Token Cap
        StudioSectionSurface(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "KEAMANAN & EFISIENSI TOKEN",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = colors.mutedForeground,
                )

                StudioPremiumSwitchRow(
                    title = "Konfirmasi Aksi Tulis",
                    subtitle = "Minta izin sebelum AI mengirim email, mengubah spreadsheet, atau menjalankan aksi mutasi.",
                    checked = draft.confirmWriteActions,
                    onCheckedChange = { draft = draft.copy(confirmWriteActions = it) },
                    accent = colors.amber,
                    modifier = Modifier.testTag("connector_confirm_write_switch"),
                )

                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Batas Tool Aktif",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = colors.emerald.copy(alpha = 0.14f),
                            border = BorderStroke(0.8.dp, colors.emerald.copy(alpha = 0.32f)),
                        ) {
                            Text(
                                text = "Maks ${draft.maxExposedTools} tools",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.emerald,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    StudioBalancedGrid(
                        items = listOf(12, 24, 48, McpConnectorConfig.MAX_EXPOSED_TOOLS),
                        columns = 4,
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 8.dp,
                    ) { cap ->
                        val selected = draft.maxExposedTools == cap
                        StudioInteractiveSurface(
                            onClick = { draft = draft.copy(maxExposedTools = cap) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) colors.emerald.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.7f),
                            borderColor = if (selected) colors.emerald.copy(alpha = 0.6f) else colors.border,
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("connector_cap_$cap"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "$cap",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) colors.emerald else colors.foreground,
                                    maxLines = 1,
                                    softWrap = false,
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

        // Inline-spinner Test Button
        StudioInteractiveSurface(
            onClick = {
                if (!isTesting && draft.url.trim().isNotBlank()) {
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
                }
            },
            enabled = !isTesting && draft.url.trim().isNotBlank(),
            shape = RoundedCornerShape(13.dp),
            color = colors.cardElevated,
            borderColor = if (isTesting) colors.primary.copy(alpha = 0.55f) else colors.border,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("connector_test_button"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.primary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Box(modifier = Modifier.size(8.dp))
                Text(
                    text = if (isTesting) "Menghubungkan & mendeteksi tools…" else "Tes Koneksi & Deteksi Tools",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isTesting) colors.primary else colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Responsive Submit Footer
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 310.dp
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StudioPrimaryButton(
                        text = if (isEditingExisting) "Simpan Perubahan" else "Simpan Konektor",
                        icon = Icons.Filled.Save,
                        enabled = canSubmit && !isTesting,
                        accent = colors.emerald,
                        onClick = { onSave(draft) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("connector_save_button"),
                    )
                    StudioSecondaryButton(
                        text = "Kembali",
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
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
                            .weight(1.45f)
                            .testTag("connector_save_button"),
                    )
                }
            }
        }
    }
}
