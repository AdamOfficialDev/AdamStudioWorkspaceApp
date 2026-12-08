package com.adamstudio.workspace.ui.components

import android.Manifest
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.StudioDialog

@Composable
fun ChatComposer(
    draft: String,
    previousDraftBeforeEnhance: String?,
    isEnhancingPrompt: Boolean,
    attachments: List<Attachment>,
    visualTarget: VisualTarget?,
    modelId: String,
    builderMode: BuilderMode,
    isStreaming: Boolean,
    isRecordingAudio: Boolean,
    recordingSeconds: Int,
    isTranscribing: Boolean,
    transcribeStatus: String,
    settings: AppSettings,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onClearVisualTarget: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onPickVisualMedia: () -> Unit,
    onPickDocuments: () -> Unit,
    onToggleVoiceInput: () -> Unit,
    onCancelRecording: () -> Unit,
    onEnhancePrompt: () -> Unit,
    onUndoEnhance: () -> Unit,
    onToggleBuilderMode: (BuilderMode) -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onSelectPersona: (String) -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    onVoicePermissionDenied: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    var showAttachMenu by remember { mutableStateOf(false) }
    var showQuickConfig by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onToggleVoiceInput()
        } else {
            onVoicePermissionDenied()
        }
    }

    val slashMatches = remember(draft) {
        if (!draft.startsWith("/") || draft.contains('\n')) emptyList()
        else {
            val token = draft.split(Regex("\\s")).firstOrNull()?.lowercase().orEmpty()
            PersonaCatalog.SLASH_PROMPTS.filter {
                it.command.startsWith(token) || it.title.lowercase().contains(token.removePrefix("/"))
            }
        }
    }

    val thinkingCaps = remember(modelId) { ModelCatalog.getModelThinkingCapabilities(modelId) }
    val validThinking = remember(modelId, settings.thinkingLevel) {
        ModelCatalog.resolveValidThinkingLevel(modelId, settings.thinkingLevel)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Slash Command Autocomplete Popup
        AnimatedVisibility(visible = slashMatches.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.popover,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = "SLASH PROMPT TEMPLATES",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    slashMatches.take(5).forEach { sp ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onDraftChange(sp.template) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sp.title, style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                                Text(sp.description, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                            }
                            Text(
                                text = sp.command,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = colors.primary,
                            )
                        }
                    }
                }
            }
        }

        // Main Composer Dock Card
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            border = BorderStroke(
                width = 1.dp,
                color = if (builderMode == BuilderMode.EMERGENT) colors.emerald.copy(alpha = 0.4f) else colors.border,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Recording / Transcribing Banner
                if (isRecordingAudio || isTranscribing) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.primary.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (isTranscribing) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.primary)
                                } else {
                                    Box(modifier = Modifier.size(9.dp).background(colors.destructive, CircleShape))
                                }
                                Text(
                                    text = if (isTranscribing) {
                                        transcribeStatus.ifBlank { "Mentranskrip suara…" }
                                    } else {
                                        "Merekam (${StudioFormatUtils.formatDuration(recordingSeconds).ifBlank { "0:00" }})…"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.foreground,
                                )
                            }
                            if (isRecordingAudio) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = onCancelRecording) { Text("Batal") }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onToggleVoiceInput() },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.Check, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                                            Text("Selesai", style = MaterialTheme.typography.labelSmall, color = colors.primaryForeground)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Visual Inspector Target Chip
                visualTarget?.let { vt ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.primary.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.Code, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "Target <${vt.selector}>",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = onClearVisualTarget, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, "Clear visual target", tint = colors.mutedForeground, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                // Attachments Strip
                if (attachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        attachments.forEach { att ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.secondary,
                                border = BorderStroke(1.dp, colors.border),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (att.kind == "image" && !att.data.isNullOrBlank()) {
                                        val bmp = remember(att.id) {
                                            runCatching {
                                                val b = Base64.decode(att.data, Base64.DEFAULT)
                                                BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap()
                                            }.getOrNull()
                                        }
                                        if (bmp != null) {
                                            Image(
                                                bitmap = bmp,
                                                contentDescription = att.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)),
                                            )
                                        }
                                    } else {
                                        Icon(Icons.Filled.Description, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                    }
                                    Column(modifier = Modifier.widthIn(max = 120.dp)) {
                                        Text(att.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            text = "${if (att.tokenExact) "" else "~"}${att.tokenCount ?: 0} tok",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = if (att.tokenExact) colors.emerald else colors.mutedForeground,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveAttachment(att.id) },
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(Icons.Filled.Close, "Remove attachment", tint = colors.mutedForeground, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                // Enhance Undo Banner
                if (previousDraftBeforeEnhance != null && !isEnhancingPrompt) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.primary.copy(alpha = 0.09f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Prompt disempurnakan oleh AI", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onUndoEnhance() }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                            Text("Undo", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                        }
                    }
                }

                // Prompt Text Input
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 42.dp, max = 148.dp)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = if (builderMode == BuilderMode.EMERGENT) {
                                stringResource(R.string.composer_placeholder_emergent)
                            } else {
                                stringResource(R.string.composer_placeholder_chat)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.mutedForeground,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.foreground),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("chat_composer_input"),
                    )
                }

                HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                // Toolbar Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        // Mode Toggle Pill (Chat vs Emergent E1)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (builderMode == BuilderMode.EMERGENT) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
                            border = BorderStroke(
                                1.dp,
                                if (builderMode == BuilderMode.EMERGENT) colors.emerald.copy(alpha = 0.45f) else colors.border,
                            ),
                            modifier = Modifier
                                .height(36.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isStreaming) {
                                    onToggleBuilderMode(
                                        if (builderMode == BuilderMode.CHAT) BuilderMode.EMERGENT else BuilderMode.CHAT
                                    )
                                }
                                .testTag("composer_mode_toggle_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = if (builderMode == BuilderMode.EMERGENT) Icons.Filled.RocketLaunch else Icons.Filled.ChatBubble,
                                    contentDescription = "Switch mode",
                                    tint = if (builderMode == BuilderMode.EMERGENT) colors.emerald else colors.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = if (builderMode == BuilderMode.EMERGENT) "E1" else "Chat",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (builderMode == BuilderMode.EMERGENT) colors.emerald else colors.foreground,
                                )
                            }
                        }

                        // Attach Picker
                        Box {
                            IconButton(
                                onClick = { showAttachMenu = true },
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("composer_attach_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AttachFile,
                                    contentDescription = stringResource(R.string.action_attach),
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showAttachMenu,
                                onDismissRequest = { showAttachMenu = false },
                                modifier = Modifier.background(colors.popover),
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Gambar / Video (Photo Picker)") },
                                    leadingIcon = { Icon(Icons.Filled.Image, null, modifier = Modifier.size(18.dp)) },
                                    onClick = { showAttachMenu = false; onPickVisualMedia() },
                                )
                                DropdownMenuItem(
                                    text = { Text("PDF, Audio, atau File Kode") },
                                    leadingIcon = { Icon(Icons.Filled.Description, null, modifier = Modifier.size(18.dp)) },
                                    onClick = { showAttachMenu = false; onPickDocuments() },
                                )
                            }
                        }

                        // Mic Voice Input
                        IconButton(
                            onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("composer_mic_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Mic,
                                contentDescription = stringResource(R.string.action_voice_input),
                                tint = if (isRecordingAudio) colors.destructive else colors.mutedForeground,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        // Enhance Prompt
                        IconButton(
                            onClick = onEnhancePrompt,
                            enabled = !isEnhancingPrompt && draft.isNotBlank(),
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("composer_enhance_button"),
                        ) {
                            if (isEnhancingPrompt) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primary)
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.AutoFixHigh,
                                    contentDescription = stringResource(R.string.action_enhance_prompt),
                                    tint = if (draft.length >= 3) colors.primary else colors.mutedForeground,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }

                        // Quick Config Popover (Model / Thinking / Search / Persona)
                        Box {
                            IconButton(
                                onClick = { showQuickConfig = true },
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("composer_quick_config_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Tune,
                                    contentDescription = "Quick model & tool settings",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showQuickConfig,
                                onDismissRequest = { showQuickConfig = false },
                                modifier = Modifier
                                    .widthIn(min = 260.dp, max = 300.dp)
                                    .background(colors.popover),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.secondary)
                                            .clickable {
                                                showQuickConfig = false
                                                onOpenDialog(StudioDialog.ModelSelector)
                                            }
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Filled.Memory, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                            Column {
                                                Text("Model Aktif", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                                Text(ModelCatalog.getModelInfo(modelId).name, style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                        Text("Ubah", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                    }

                                    if (thinkingCaps.supported) {
                                        Text("Thinking Level", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            thinkingCaps.supportedLevels.forEach { lvl ->
                                                val sel = validThinking == lvl
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = if (sel) colors.primary else colors.secondary,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .clickable {
                                                            onUpdateSettings(
                                                                settings.copy(
                                                                    thinkingLevel = lvl,
                                                                    includeThoughts = lvl != ThinkingLevel.OFF,
                                                                )
                                                            )
                                                        },
                                                ) {
                                                    Text(
                                                        text = lvl.id.uppercase(),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (sel) colors.primaryForeground else colors.foreground,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(Icons.Filled.Public, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                            Text("Google Search", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Switch(
                                            checked = settings.enableGoogleSearch,
                                            onCheckedChange = { onUpdateSettings(settings.copy(enableGoogleSearch = it)) },
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(Icons.Filled.Link, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                            Text("URL Context", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Switch(
                                            checked = settings.enableUrlContext,
                                            onCheckedChange = { onUpdateSettings(settings.copy(enableUrlContext = it)) },
                                        )
                                    }

                                    Text("Persona Cepat", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        PersonaCatalog.PRESETS.forEach { preset ->
                                            val sel = settings.activePersonaId == preset.id
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (sel) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable { onSelectPersona(preset.id) },
                                            ) {
                                                Text(
                                                    text = preset.name,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (sel) colors.primary else colors.foreground,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                                )
                                            }
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text("Voice Mode: ${settings.sttMode.label}", style = MaterialTheme.typography.bodySmall)
                                        TextButton(
                                            onClick = {
                                                val nextStt = if (settings.sttMode == SttMode.AI) SttMode.BROWSER else SttMode.AI
                                                onUpdateSettings(settings.copy(sttMode = nextStt))
                                            },
                                        ) { Text("Ganti") }
                                    }
                                }
                            }
                        }
                    }

                    // Send or Stop CTA Button
                    val canSend = draft.isNotBlank() || attachments.isNotEmpty()
                    Surface(
                        shape = CircleShape,
                        color = when {
                            isStreaming -> colors.destructive
                            canSend -> colors.primary
                            else -> colors.secondary
                        },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(enabled = isStreaming || canSend) {
                                if (isStreaming) onStop() else onSend()
                            }
                            .testTag(if (isStreaming) "stop_stream_button" else "send_message_button"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isStreaming) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send,
                                contentDescription = if (isStreaming) stringResource(R.string.action_stop) else stringResource(R.string.action_send),
                                tint = when {
                                    isStreaming -> colors.foreground
                                    canSend -> colors.primaryForeground
                                    else -> colors.mutedForeground
                                },
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
