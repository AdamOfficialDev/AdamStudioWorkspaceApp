package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.ui.components.StudioBiometricGate
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.paletteForSkin

@Composable
internal fun SettingsAppearanceTab(
    draft: AppSettings,
    onDraftChange: (AppSettings) -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioSectionSurface(accent = colors.primary) {
        SectionTitleWithIcon(
            icon = Icons.Filled.Palette,
            title = "Skin Tema Workspace",
            accent = colors.primary,
        )
        val skinRows = remember { ThemeSkin.entries.chunked(2) }
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            skinRows.forEach { rowSkins ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    rowSkins.forEach { skinOption ->
                        val palette = remember(skinOption) { paletteForSkin(skinOption) }
                        val selected = draft.skin == skinOption
                        val bg by animateColorAsState(
                            targetValue = if (selected) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.68f),
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "skin_card_bg",
                        )
                        val border by animateColorAsState(
                            targetValue = if (selected) colors.primary else colors.border,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "skin_card_border",
                        )
                        StudioInteractiveSurface(
                            onClick = { onDraftChange(draft.copy(skin = skinOption)) },
                            shape = RoundedCornerShape(15.dp),
                            color = bg,
                            borderColor = border,
                            borderWidth = if (selected) 1.5.dp else 1.dp,
                            pressedScale = 0.965f,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("theme_skin_${skinOption.id}"),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                // Mini Live UI Swatch Preview
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = palette.background,
                                    border = BorderStroke(1.dp, palette.border),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Box(Modifier.size(7.dp).background(palette.primary, CircleShape))
                                                Box(Modifier.size(7.dp).background(palette.emerald, CircleShape))
                                                Box(Modifier.size(7.dp).background(palette.violet, CircleShape))
                                            }
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Filled.CheckCircle,
                                                    contentDescription = "Aktif",
                                                    tint = palette.primary,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(0.75f)
                                                .height(6.dp)
                                                .background(palette.card, RoundedCornerShape(4.dp)),
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(26.dp)
                                                    .height(7.dp)
                                                    .background(palette.primary, RoundedCornerShape(4.dp)),
                                            )
                                        }
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = skinOption.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) colors.primary else colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = skinOption.tagline,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 10.5.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (rowSkins.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    StudioSectionSurface(accent = colors.violet) {
        SectionTitleWithIcon(
            icon = Icons.Filled.Tune,
            title = "Kerapatan Antarmuka",
            accent = colors.violet,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DensityMode.entries.forEach { mode ->
                val selected = draft.density == mode
                StudioSelectablePill(
                    label = mode.label,
                    selected = selected,
                    onClick = { onDraftChange(draft.copy(density = mode)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Text(
            text = if (draft.density == DensityMode.COMPACT) {
                "Padat: memperkecil tinggi header, jarak antar-pesan, padding bubble, serta daftar riwayat di sidebar."
            } else {
                "Nyaman: memberi jarak lega pada header, kartu respons AI, welcome screen, dan daftar sesi."
            },
            style = MaterialTheme.typography.bodySmall,
            fontSize = 11.5.sp,
            color = colors.mutedForeground,
        )
    }
}

@Composable
internal fun SettingsDataTab(
    includeSecretsInBackup: Boolean,
    onIncludeSecretsChange: (Boolean) -> Unit,
    onExportBackup: (includeSecrets: Boolean) -> Unit,
    onImportBackup: () -> Unit,
    onRequestClearAll: () -> Unit,
    onOpenUniversalTracker: () -> Unit = {},
    trackerUnreadIssueCount: Int = 0,
    trackerHasUnviewedCrash: Boolean = false,
    onShowToast: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current

    StudioSectionSurface(accent = colors.primary) {
        SectionTitleWithIcon(
            icon = Icons.Filled.Storage,
            title = "Backup & Portabilitas (JSON)",
            accent = colors.primary,
        )
        Text(
            text = "Simpan seluruh percakapan, pengaturan, dan proyek IDE ke file JSON portabel atau pulihkan kapan saja. Secara default semua API Key & token disensor agar aman dibagikan.",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 12.sp,
            color = colors.mutedForeground,
        )

        StudioPremiumSwitchRow(
            title = "Sertakan API Key (butuh verifikasi Biometric)",
            subtitle = if (includeSecretsInBackup) {
                "Aktif — API Key Gemini, GitHub PAT, Daytona, Cloudflare, & token preview akan ikut diekspor plaintext."
            } else {
                "Aman — semua API key & token (termasuk Cloudflare dan preview) dikosongkan otomatis."
            },
            checked = includeSecretsInBackup,
            onCheckedChange = { wantInclude ->
                if (!wantInclude) {
                    onIncludeSecretsChange(false)
                } else {
                    StudioBiometricGate.authenticate(
                        context = context,
                        title = "Ekspor Backup dengan Secret Key",
                        subtitle = "Verifikasi identitas untuk menyertakan API Key & token dalam file JSON.",
                        onSuccess = { onIncludeSecretsChange(true) },
                        onError = { msg -> onShowToast(msg) },
                    )
                }
            },
            accent = colors.amber,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            StudioInteractiveSurface(
                onClick = {
                    if (includeSecretsInBackup) {
                        StudioBiometricGate.authenticate(
                            context = context,
                            title = "Konfirmasi Ekspor Secret Key",
                            subtitle = "Konfirmasi identitas sebelum mengekspor JSON berisi secret key.",
                            onSuccess = { onExportBackup(true) },
                            onError = { msg -> onShowToast(msg) },
                        )
                    } else {
                        onExportBackup(false)
                    }
                },
                shape = RoundedCornerShape(14.dp),
                color = colors.primary.copy(alpha = 0.13f),
                borderColor = colors.primary.copy(alpha = 0.4f),
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_export_backup_button"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(colors.primary.copy(alpha = 0.18f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Backup, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                    }
                    Text("Ekspor Backup", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                    Text(
                        text = if (includeSecretsInBackup) "Termasuk API Key (plaintext)" else "Arsip .json aman (tanpa key)",
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = if (includeSecretsInBackup) colors.amber else colors.mutedForeground,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = onImportBackup,
                shape = RoundedCornerShape(14.dp),
                color = colors.background.copy(alpha = 0.72f),
                borderColor = colors.border,
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_import_backup_button"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(colors.secondary, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Restore, null, tint = colors.foreground, modifier = Modifier.size(18.dp))
                    }
                    Text("Pulihkan Data", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                    Text("Impor .json (key lama dipertahankan)", style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = colors.mutedForeground)
                }
            }
        }
    }

    StudioSectionSurface(accent = colors.violet) {
        SectionTitleWithIcon(
            icon = Icons.Filled.BugReport,
            title = "Diagnostik & Universal Tracker",
            accent = colors.violet,
        )
        Text(
            text = "Rekam otomatis error, event Live/Duplex, HTTP, KeyPool, Daytona, MCP, dan crash lokal. API Key & token disensor otomatis sebelum disimpan.",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 12.sp,
            color = colors.mutedForeground,
        )
        StudioInteractiveSurface(
            onClick = onOpenUniversalTracker,
            shape = RoundedCornerShape(13.dp),
            color = colors.violet.copy(alpha = 0.12f),
            borderColor = colors.violet.copy(alpha = 0.40f),
            pressedBorderColor = colors.violet,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_open_universal_tracker_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(colors.violet.copy(alpha = 0.18f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.BugReport, null, tint = colors.violet, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Buka Universal Tracker",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                    Text(
                        text = if (trackerHasUnviewedCrash) {
                            "Crash terdeteksi pada sesi sebelumnya — ketuk untuk melihat"
                        } else {
                            "Lihat, filter, download (.json), atau bagikan log error"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = if (trackerHasUnviewedCrash) colors.destructive else colors.mutedForeground,
                    )
                }
                if (trackerUnreadIssueCount > 0 || trackerHasUnviewedCrash) {
                    val badgeColor = if (trackerHasUnviewedCrash) colors.destructive else colors.amber
                    val badgeText = when {
                        trackerHasUnviewedCrash -> "CRASH"
                        trackerUnreadIssueCount > 99 -> "99+"
                        else -> trackerUnreadIssueCount.toString()
                    }
                    Box(
                        modifier = Modifier
                            .background(badgeColor.copy(alpha = 0.2f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("settings_tracker_unread_badge"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                        )
                    }
                }
            }
        }
    }

    StudioSectionSurface(
        accent = colors.destructive,
        borderColor = colors.destructive.copy(alpha = 0.35f),
    ) {
        SectionTitleWithIcon(
            icon = Icons.Filled.DeleteForever,
            title = "Zona Berbahaya",
            accent = colors.destructive,
        )
        StudioInteractiveSurface(
            onClick = onRequestClearAll,
            shape = RoundedCornerShape(13.dp),
            color = colors.destructive.copy(alpha = 0.1f),
            borderColor = colors.destructive.copy(alpha = 0.38f),
            pressedBorderColor = colors.destructive,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_clear_all_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(colors.destructive.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.DeleteForever, null, tint = colors.destructive, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hapus Semua Percakapan", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.destructive)
                    Text("Bersihkan seluruh riwayat chat lokal secara permanen", style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = colors.mutedForeground)
                }
            }
        }
    }
}
