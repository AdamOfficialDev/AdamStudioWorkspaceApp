package com.adamstudio.workspace.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
fun DaytonaCustomSandboxDialog(
    visible: Boolean,
    creating: Boolean = false,
    errorMessage: String? = null,
    initialSeed: DaytonaCreateSandboxRequest? = null,
    onDismiss: () -> Unit,
    onCreate: (DaytonaCreateSandboxRequest) -> Unit,
) {
    if (!visible) return
    val colors = LocalStudioColors.current

    val standardSnapshots = remember { setOf("daytona-large", "daytona-medium", "daytona-small") }
    val seedSnapshot = initialSeed?.snapshot?.takeIf { it.isNotBlank() }
    var vmName by remember(visible, initialSeed) { mutableStateOf(initialSeed?.name.orEmpty()) }
    var snapshotChoice by remember(visible, initialSeed) {
        mutableStateOf(
            when {
                seedSnapshot == null -> "daytona-large"
                seedSnapshot in standardSnapshots -> seedSnapshot
                else -> "custom"
            },
        )
    }
    var customSnapshot by remember(visible, initialSeed) {
        mutableStateOf(if (seedSnapshot != null && seedSnapshot !in standardSnapshots) seedSnapshot else "")
    }
    var language by remember(visible, initialSeed) { mutableStateOf(initialSeed?.language ?: "typescript") }
    var autoStopMinutes by remember(visible, initialSeed) { mutableIntStateOf(initialSeed?.autoStopInterval ?: 0) }
    var autoArchiveMinutes by remember(visible, initialSeed) { mutableIntStateOf(initialSeed?.autoArchiveInterval ?: 1440) }
    var autoDeleteMinutes by remember(visible, initialSeed) { mutableIntStateOf(initialSeed?.autoDeleteInterval ?: -1) }
    var cpuChoice by remember(visible, initialSeed) {
        mutableStateOf<Int?>(if (initialSeed != null) initialSeed.cpu else 2)
    }
    var memoryChoice by remember(visible, initialSeed) {
        mutableStateOf<Int?>(if (initialSeed != null) initialSeed.memory else 4)
    }
    var diskChoice by remember(visible, initialSeed) {
        mutableStateOf<Int?>(if (initialSeed != null) initialSeed.disk else 20)
    }
    var isPublic by remember(visible, initialSeed) { mutableStateOf(initialSeed?.isPublic ?: true) }

    StudioAnimatedDialogShell(
        onDismiss = { if (!creating) onDismiss() },
        accentColor = colors.emerald,
        maxWidth = 540.dp,
        maxHeight = 680.dp,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.CloudQueue,
            title = "Buat Daytona VM Custom",
            subtitle = "Atur snapshot, runtime, resource, Always-On & auto-delete secara penuh",
            badgeText = "CUSTOM VM",
            accent = colors.emerald,
            onDismiss = { if (!creating) onDismiss() },
        )
        HorizontalDivider(color = colors.border)

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.destructive,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            StudioInputField(
                value = vmName,
                onValueChange = { vmName = it },
                inputTestTag = "custom_vm_name_input",
                label = "Nama VM (Opsional)",
                placeholder = "mis. prod-fullstack-app",
                accent = colors.emerald,
                showClearButton = true,
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Snapshot Preset",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.mutedForeground,
                )
                StudioBalancedGrid(
                    items = listOf("daytona-large", "daytona-medium", "daytona-small", "custom"),
                    columns = 2,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { preset ->
                    val active = snapshotChoice == preset
                    DialogPresetChip(
                        label = if (preset == "custom") "Custom" else preset,
                        selected = active,
                        accent = colors.emerald,
                        testTag = "custom_vm_snapshot_$preset",
                        fillWidth = true,
                        onClick = { snapshotChoice = preset },
                    )
                }
                if (snapshotChoice == "custom") {
                    StudioInputField(
                        value = customSnapshot,
                        onValueChange = { customSnapshot = it },
                        inputTestTag = "custom_vm_snapshot_input",
                        placeholder = "nama-snapshot-daytona",
                        monospace = true,
                        accent = colors.emerald,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Runtime Language",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.mutedForeground,
                )
                StudioBalancedGrid(
                    items = listOf("typescript", "python", "javascript"),
                    columns = 3,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { lang ->
                    DialogPresetChip(
                        label = lang,
                        selected = language == lang,
                        accent = colors.primary,
                        testTag = "custom_vm_lang_$lang",
                        fillWidth = true,
                        onClick = { language = lang },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Auto-Stop Interval",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.mutedForeground,
                )
                StudioBalancedGrid(
                    items = listOf(
                        0 to "Always-On (0m)",
                        15 to "15m",
                        60 to "60m",
                        360 to "6 Jam",
                    ),
                    columns = 2,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { (mins, label) ->
                    DialogPresetChip(
                        label = label,
                        selected = autoStopMinutes == mins,
                        accent = colors.emerald,
                        testTag = "custom_vm_autostop_$mins",
                        fillWidth = true,
                        onClick = { autoStopMinutes = mins },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Auto-Archive Policy",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.mutedForeground,
                )
                StudioBalancedGrid(
                    items = listOf(
                        0 to "Max (0)",
                        60 to "1 Jam",
                        1440 to "24 Jam",
                        10080 to "7 Hari",
                    ),
                    columns = 2,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { (mins, label) ->
                    DialogPresetChip(
                        label = label,
                        selected = autoArchiveMinutes == mins,
                        accent = colors.primary,
                        testTag = "custom_vm_autoarchive_$mins",
                        fillWidth = true,
                        onClick = { autoArchiveMinutes = mins },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Auto-Delete Policy",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.mutedForeground,
                )
                StudioBalancedGrid(
                    items = listOf(
                        -1 to "Never (-1)",
                        1440 to "24 Jam",
                        10080 to "7 Hari",
                    ),
                    columns = 3,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { (mins, label) ->
                    DialogPresetChip(
                        label = label,
                        selected = autoDeleteMinutes == mins,
                        accent = colors.amber,
                        testTag = "custom_vm_autodelete_$mins",
                        fillWidth = true,
                        onClick = { autoDeleteMinutes = mins },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Compute Resources (Opsional)",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.mutedForeground,
                )
                StudioBalancedGrid(
                    items = listOf(
                        Triple(1, 2, 10) to "1vCPU / 2GB",
                        Triple(2, 4, 20) to "2vCPU / 4GB",
                        Triple(4, 8, 40) to "4vCPU / 8GB",
                        Triple(null, null, null) to "Default Snapshot",
                    ),
                    columns = 2,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { (res, label) ->
                    val active = cpuChoice == res.first && memoryChoice == res.second && diskChoice == res.third
                    DialogPresetChip(
                        label = label,
                        selected = active,
                        accent = colors.primary,
                        testTag = "custom_vm_res_${res.first ?: 0}",
                        fillWidth = true,
                        onClick = {
                            cpuChoice = res.first
                            memoryChoice = res.second
                            diskChoice = res.third
                        },
                    )
                }
            }

            StudioPremiumSwitchRow(
                title = "Public Hosting URL",
                subtitle = "Buka port preview secara publik tanpa preview token",
                checked = isPublic,
                onCheckedChange = { isPublic = it },
                accent = colors.emerald,
                modifier = Modifier.testTag("custom_vm_public_switch"),
            )
        }

        HorizontalDivider(color = colors.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioSecondaryButton(
                text = "Batal",
                onClick = onDismiss,
                enabled = !creating,
                modifier = Modifier
                    .weight(0.4f)
                    .testTag("custom_vm_cancel_button"),
            )
            StudioPrimaryButton(
                text = if (creating) "Membuat VM…" else "Buat & Hubungkan VM",
                onClick = {
                    val effectiveSnapshot = if (snapshotChoice == "custom") {
                        customSnapshot.trim().ifBlank { null }
                    } else {
                        snapshotChoice
                    }
                    onCreate(
                        DaytonaCreateSandboxRequest(
                            name = vmName.trim().ifBlank { null },
                            snapshot = effectiveSnapshot,
                            language = language,
                            isPublic = isPublic,
                            autoStopInterval = autoStopMinutes,
                            autoArchiveInterval = autoArchiveMinutes,
                            autoDeleteInterval = autoDeleteMinutes,
                            cpu = cpuChoice,
                            memory = memoryChoice,
                            disk = diskChoice,
                        ),
                    )
                },
                enabled = !creating,
                loading = creating,
                icon = Icons.Filled.RocketLaunch,
                accent = colors.emerald,
                modifier = Modifier
                    .weight(0.6f)
                    .testTag("custom_vm_submit_button"),
            )
        }
    }
}

@Composable
private fun DialogPresetChip(
    label: String,
    selected: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    testTag: String,
    fillWidth: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = if (selected) accent.copy(alpha = 0.16f) else colors.secondary,
        borderColor = if (selected) accent.copy(alpha = 0.55f) else colors.border,
        pressedScale = 0.94f,
        modifier = Modifier
            .let { if (fillWidth) it.fillMaxWidth() else it }
            .testTag(testTag),
    ) {
        Box(
            modifier = Modifier
                .let { if (fillWidth) it.fillMaxWidth() else it }
                .padding(horizontal = 8.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) accent else colors.foreground,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
