package com.adamstudio.workspace.ui.dialogs

import android.graphics.BitmapFactory
import android.util.Base64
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UniversalChatImporter
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ContextManagerDialog(
    conversation: Conversation?,
    settings: AppSettings,
    telemetry: ContextTelemetry,
    isCompacting: Boolean,
    compactProgress: String,
    onUpdateConfig: (ConversationContextConfig) -> Unit,
    onCompactWithAi: (Int) -> Unit,
    onResetCompacted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val resolved = remember(settings, conversation) {
        ContextManagerEngine.resolveEffectiveContextConfig(settings, conversation)
    }
    var mode by remember(resolved) { mutableStateOf(resolved.contextMode) }
    var recentCount by remember(resolved) { mutableStateOf(resolved.recentMessages) }
    var autoSummarize by remember(resolved) { mutableStateOf(resolved.autoSummarize) }
    var dedupeCode by remember(resolved) { mutableStateOf(resolved.dedupeOldCode) }
    var smartRecall by remember(resolved) { mutableStateOf(resolved.smartRecall) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 650.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Memory, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                        Text("Manajemen Memori Konteks", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }

                HorizontalDivider(color = colors.border)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, if (telemetry.isOverFreeTier) colors.amber.copy(alpha = 0.5f) else colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Estimasi Terpakai", style = MaterialTheme.typography.labelMedium, color = colors.mutedForeground)
                                Text(
                                    text = "${StudioFormatUtils.formatCompactTokens(telemetry.tokenEstimate)} / ${StudioFormatUtils.formatCompactTokens(telemetry.contextLimit)} (${telemetry.usagePct}%)",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    color = if (telemetry.isOverFreeTier) colors.amber else colors.foreground,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (telemetry.usagePct / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                                color = if (telemetry.isOverFreeTier) colors.amber else colors.primary,
                            )
                            if (telemetry.isOverFreeTier) {
                                Text(
                                    text = "Melebihi batas nyaman >250k token. Gunakan Smart Rolling atau Padatkan Konteks untuk menjaga kecepatan dan kuota.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.amber,
                                )
                            }
                            conversation?.compactedContext?.let { cc ->
                                Text(
                                    text = "Aktif diringkas: ${cc.archivedCount ?: 0} pesan diarsip (${cc.estimatedTokens} tok ringkasan).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.emerald,
                                )
                            }
                        }
                    }

                    Text("Mode Sesi Ini", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ContextMode.entries.forEach { m ->
                            FilterChip(
                                selected = mode == m,
                                onClick = { mode = m },
                                label = { Text(m.label) },
                            )
                        }
                    }

                    Text("Pertahankan $recentCount pesan terbaru", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                    Slider(
                        value = recentCount.toFloat(),
                        onValueChange = { recentCount = it.roundToInt().coerceIn(4, 40) },
                        valueRange = 4f..40f,
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Auto-Summarize Pesan Lama", style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
                        Switch(checked = autoSummarize, onCheckedChange = { autoSummarize = it })
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Deduplikasi Blok Kode Lama", style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
                        Switch(checked = dedupeCode, onCheckedChange = { dedupeCode = it })
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Smart Recall Arsip", style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
                        Switch(checked = smartRecall, onCheckedChange = { smartRecall = it })
                    }

                    if (conversation != null) {
                        Button(
                            onClick = { onCompactWithAi(recentCount) },
                            enabled = !isCompacting,
                            modifier = Modifier.fillMaxWidth().testTag("context_compact_now_button"),
                        ) {
                            if (isCompacting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primaryForeground)
                                Spacer(Modifier.width(8.dp))
                                Text(compactProgress.ifBlank { "Meringkas Konteks…" })
                            } else {
                                Icon(Icons.Filled.Compress, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Padatkan Konteks dengan AI Sekarang")
                            }
                        }

                        if (conversation.compactedContext != null) {
                            OutlinedButton(
                                onClick = onResetCompacted,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Hapus Ringkasan (Kembali ke Riwayat Penuh)")
                            }
                        }
                    }
                }

                HorizontalDivider(color = colors.border)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("Tutup") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onUpdateConfig(
                                ConversationContextConfig(
                                    contextMode = mode,
                                    recentMessages = recentCount,
                                    autoSummarize = autoSummarize,
                                    dedupeOldCode = dedupeCode,
                                    smartRecall = smartRecall,
                                )
                            )
                            onDismiss()
                        },
                        enabled = conversation != null,
                    ) {
                        Text("Simpan Sesi")
                    }
                }
            }
        }
    }
}

@Composable
fun GitHubConnectorDialog(
    hasToken: Boolean,
    connectedProject: GitHubProjectContext?,
    onListRepos: suspend () -> Result<List<GitHubRepoSummary>>,
    onConnectRepo: suspend (String, String, String?) -> Result<GitHubProjectContext>,
    onPinFiles: (List<String>) -> Unit,
    onCloneToIde: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenSettingsKeys: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()

    var slugInput by remember(connectedProject) {
        mutableStateOf(connectedProject?.let { "${it.owner}/${it.repo}" } ?: "")
    }
    var branchInput by remember(connectedProject) {
        mutableStateOf(connectedProject?.branch ?: "")
    }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf<List<GitHubRepoSummary>>(emptyList()) }
    var treeQuery by remember { mutableStateOf("") }
    val selectedTreePaths = remember(connectedProject) {
        mutableStateListOf<String>().apply {
            connectedProject?.pinnedFiles?.forEach { add(it.path) }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 680.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Source, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                        Text("GitHub Repo Connector", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }

                HorizontalDivider(color = colors.border)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!hasToken) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.amber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Tambahkan GitHub PAT di Settings untuk repo privat & daftar repo otomatis.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.foreground,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = onOpenSettingsKeys) { Text("Isi PAT") }
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    loading = true
                                    errorMsg = null
                                    onListRepos().onSuccess { repos = it }.onFailure { errorMsg = it.message }
                                    loading = false
                                }
                            },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Muat Daftar Repository GitHub Saya")
                        }
                    }

                    if (repos.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Pilih Repository (${repos.size})", style = MaterialTheme.typography.labelMedium, color = colors.mutedForeground)
                            repos.take(12).forEach { r ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.card,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            slugInput = r.fullName
                                            branchInput = r.defaultBranch
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(r.fullName, style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, color = colors.foreground)
                                        Text(r.defaultBranch, style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = slugInput,
                        onValueChange = { slugInput = it },
                        label = { Text("Repository (owner/repo atau URL GitHub)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("github_repo_slug_input"),
                    )

                    OutlinedTextField(
                        value = branchInput,
                        onValueChange = { branchInput = it },
                        label = { Text("Branch (kosongkan = default)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = {
                            val parts = slugInput.trim()
                                .removePrefix("https://github.com/")
                                .removeSuffix(".git")
                                .trim('/')
                                .split('/')
                            if (parts.size < 2) {
                                errorMsg = "Format harus owner/repo"
                                return@Button
                            }
                            scope.launch {
                                loading = true
                                errorMsg = null
                                onConnectRepo(parts[0], parts[1], branchInput.ifBlank { null })
                                    .onFailure { errorMsg = it.message }
                                loading = false
                            }
                        },
                        enabled = !loading && slugInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("github_connect_button"),
                    ) {
                        if (loading) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primaryForeground)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("Hubungkan Repository")
                    }

                    errorMsg?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = colors.destructive)
                    }

                    if (connectedProject != null) {
                        HorizontalDivider(color = colors.border)
                        Text(
                            text = "Terhubung: ${connectedProject.owner}/${connectedProject.repo} @ ${connectedProject.branch} (${connectedProject.totalFiles} file)",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.emerald,
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onCloneToIde()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f).testTag("github_clone_ide_button"),
                            ) {
                                Icon(Icons.Filled.Code, null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Klon ke IDE")
                            }
                            OutlinedButton(
                                onClick = onDisconnect,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Lepas")
                            }
                        }

                        OutlinedTextField(
                            value = treeQuery,
                            onValueChange = { treeQuery = it },
                            label = { Text("Filter file untuk disematkan ke AI (${selectedTreePaths.size} dipilih)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        val filteredPaths = remember(connectedProject.treePaths, treeQuery) {
                            val q = treeQuery.trim().lowercase()
                            connectedProject.treePaths
                                .filter { q.isEmpty() || it.lowercase().contains(q) }
                                .take(40)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            filteredPaths.forEach { p ->
                                val checked = selectedTreePaths.contains(p)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            if (checked) selectedTreePaths.remove(p) else if (selectedTreePaths.size < 16) selectedTreePaths.add(p)
                                        }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = {
                                            if (checked) selectedTreePaths.remove(p) else if (selectedTreePaths.size < 16) selectedTreePaths.add(p)
                                        },
                                    )
                                    Text(
                                        text = p,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = {
                                onPinFiles(selectedTreePaths.toList())
                                onDismiss()
                            },
                            enabled = selectedTreePaths.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Sematkan ${selectedTreePaths.size} File ke Konteks")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GitHubPushDialog(
    hasToken: Boolean,
    defaultRepoSlug: String,
    defaultBranch: String,
    onAnalyzeDiff: suspend (String, String, String, Boolean, Boolean) -> Result<GitHubDiffSummary>,
    onGenerateCommit: suspend (GitHubDiffSummary, Boolean) -> Result<String>,
    onExecutePush: suspend (String, String, String, String, Boolean, Boolean) -> GitHubPushResult,
    onOpenSettingsKeys: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    var repoSlug by remember { mutableStateOf(defaultRepoSlug) }
    var branch by remember { mutableStateOf(defaultBranch.ifBlank { "main" }) }
    var includeWorkflows by remember { mutableStateOf(false) }
    var createBranch by remember { mutableStateOf(false) }
    var commitMessage by remember { mutableStateOf("feat: update workspace from Adam Studio Android") }

    var busy by remember { mutableStateOf(false) }
    var diffSummary by remember { mutableStateOf<GitHubDiffSummary?>(null) }
    var pushResult by remember { mutableStateOf<GitHubPushResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 660.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.CloudUpload, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                        Text("Smart GitHub Push", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }

                HorizontalDivider(color = colors.border)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!hasToken) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.amber.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("GitHub PAT wajib diisi untuk Push.", style = MaterialTheme.typography.bodySmall, color = colors.foreground, modifier = Modifier.weight(1f))
                                TextButton(onClick = onOpenSettingsKeys) { Text("Buka Settings") }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = repoSlug,
                        onValueChange = { repoSlug = it },
                        label = { Text("Target Repo (owner/repo)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = branch,
                        onValueChange = { branch = it },
                        label = { Text("Branch Target") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Sertakan .github/workflows", style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
                        Switch(checked = includeWorkflows, onCheckedChange = { includeWorkflows = it })
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Buat Branch Baru Jika Belum Ada", style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
                        Switch(checked = createBranch, onCheckedChange = { createBranch = it })
                    }

                    OutlinedButton(
                        onClick = {
                            val parts = repoSlug.trim().trim('/').split('/')
                            if (parts.size < 2) {
                                errorMsg = "Isi owner/repo dengan benar"
                                return@OutlinedButton
                            }
                            scope.launch {
                                busy = true
                                errorMsg = null
                                onAnalyzeDiff(parts[0], parts[1], branch.trim(), includeWorkflows, createBranch)
                                    .onSuccess { diffSummary = it }
                                    .onFailure { errorMsg = it.message }
                                busy = false
                            }
                        },
                        enabled = !busy && hasToken && repoSlug.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("github_analyze_diff_button"),
                    ) {
                        Text("Analisis Perubahan (Diff)")
                    }

                    diffSummary?.let { diff ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.card,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "+${diff.addedPaths.size} ditambah  •  ~${diff.modifiedPaths.size} diubah  •  -${diff.deletedPaths.size} dihapus  •  ${diff.unchangedCount} sama",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.foreground,
                                )
                                if (diff.missingWorkflowScope) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                                        Text("PAT tidak memiliki scope 'workflow'.", style = MaterialTheme.typography.bodySmall, color = colors.amber)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                busy = true
                                                onGenerateCommit(diff, false).onSuccess { commitMessage = it }.onFailure { errorMsg = it.message }
                                                busy = false
                                            }
                                        },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f),
                                    ) { Text("AI Commit Short") }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                busy = true
                                                onGenerateCommit(diff, true).onSuccess { commitMessage = it }.onFailure { errorMsg = it.message }
                                                busy = false
                                            }
                                        },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f),
                                    ) { Text("AI Commit Detail") }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = commitMessage,
                        onValueChange = { commitMessage = it },
                        label = { Text("Commit Message") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    errorMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.destructive) }

                    pushResult?.let { res ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (res.ok) colors.emerald.copy(alpha = 0.14f) else colors.destructive.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, if (res.ok) colors.emerald else colors.destructive),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(res.message, style = MaterialTheme.typography.bodySmall, color = colors.foreground)
                                res.commitUrl?.let { url ->
                                    TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                                        Icon(Icons.Filled.Link, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Buka Commit di GitHub")
                                    }
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val parts = repoSlug.trim().trim('/').split('/')
                            if (parts.size < 2) {
                                errorMsg = "Isi owner/repo dengan benar"
                                return@Button
                            }
                            scope.launch {
                                busy = true
                                errorMsg = null
                                pushResult = onExecutePush(parts[0], parts[1], branch.trim(), commitMessage.trim(), includeWorkflows, createBranch)
                                busy = false
                            }
                        },
                        enabled = !busy && hasToken && repoSlug.isNotBlank() && commitMessage.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("github_push_execute_button"),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primaryForeground)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("Push ke GitHub")
                    }
                }
            }
        }
    }
}

@Composable
fun ImportChatDialog(
    onPickImportFile: ((String) -> Unit) -> Unit,
    onImportParsed: (ParsedImportResult) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var rawText by remember { mutableStateOf("") }
    val parsed = remember(rawText) {
        if (rawText.isBlank()) null else UniversalChatImporter.parseImportedChatContent(rawText)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 640.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.FileUpload, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                        Text("Impor Percakapan AI", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }
                HorizontalDivider(color = colors.border)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Mendukung JSON Google AI Studio, ChatGPT, Claude, Adam Studio Backup, dan Markdown/Text (User: / Assistant:).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )

                    OutlinedButton(
                        onClick = { onPickImportFile { content -> rawText = content } },
                        modifier = Modifier.fillMaxWidth().testTag("import_pick_file_button"),
                    ) {
                        Icon(Icons.Filled.FileUpload, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pilih File (.json / .md / .txt)")
                    }

                    OutlinedTextField(
                        value = rawText,
                        onValueChange = { rawText = it },
                        label = { Text("Atau paste teks / JSON di sini") },
                        minLines = 6,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth().testTag("import_paste_input"),
                    )

                    parsed?.let { p ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (p.ok) colors.emerald.copy(alpha = 0.12f) else colors.destructive.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, if (p.ok) colors.emerald else colors.destructive),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (p.ok) {
                                    Text("Format: ${p.sourceLabel ?: "Terdeteksi"}", style = MaterialTheme.typography.labelMedium, color = colors.emerald)
                                    Text("Judul: ${p.title ?: "Imported Session"}", style = MaterialTheme.typography.bodySmall, color = colors.foreground)
                                    Text("${p.messages.size} pesan • ~${StudioFormatUtils.formatCompactTokens(p.estimatedTokens)} token", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                } else {
                                    Text(p.error ?: "Format tidak dikenali", style = MaterialTheme.typography.bodySmall, color = colors.destructive)
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (parsed != null && parsed.ok) {
                                onImportParsed(parsed)
                                onDismiss()
                            }
                        },
                        enabled = parsed?.ok == true,
                        modifier = Modifier.fillMaxWidth().testTag("import_confirm_button"),
                    ) {
                        Text("Impor Sekarang")
                    }
                }
            }
        }
    }
}

@Composable
fun BookmarksDialog(
    conversations: List<Conversation>,
    onSelectConversation: (String) -> Unit,
    onUnstarMessage: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val starred = remember(conversations) {
        conversations.flatMap { conv ->
            conv.messages.filter { it.starred }.map { msg -> conv to msg }
        }.sortedByDescending { it.second.createdAt }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 600.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Bookmark, null, tint = colors.amber, modifier = Modifier.size(20.dp))
                        Text("Pesan Ditandai (${starred.size})", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }
                HorizontalDivider(color = colors.border)

                if (starred.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("Belum ada pesan yang di-bookmark.", style = MaterialTheme.typography.bodyMedium, color = colors.mutedForeground)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(starred, key = { "${it.first.id}:${it.second.id}" }) { (conv, msg) ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.card,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        onSelectConversation(conv.id)
                                        onDismiss()
                                    },
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(conv.title, style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(msg.content, style = MaterialTheme.typography.bodySmall, color = colors.foreground, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    }
                                    IconButton(onClick = { onUnstarMessage(conv.id, msg.id) }, modifier = Modifier.size(36.dp)) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Hapus bookmark", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CommandPaletteDialog(
    conversations: List<Conversation>,
    builderMode: BuilderMode,
    onNewChat: () -> Unit,
    onToggleBuilderMode: (BuilderMode) -> Unit,
    onCycleSkin: () -> Unit,
    onToggleZen: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    onSelectConversation: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var query by remember { mutableStateOf("") }

    data class CmdAction(val id: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val action: () -> Unit)

    val actions = listOf(
        CmdAction("new", "Percakapan Baru", Icons.Filled.Add) { onNewChat(); onDismiss() },
        CmdAction(
            "mode",
            if (builderMode == BuilderMode.EMERGENT) "Ganti ke Chat Mode" else "Ganti ke Emergent E1 IDE",
            Icons.Filled.RocketLaunch,
        ) {
            onToggleBuilderMode(if (builderMode == BuilderMode.EMERGENT) BuilderMode.CHAT else BuilderMode.EMERGENT)
            onDismiss()
        },
        CmdAction("model", "Pilih Model Gemini", Icons.Filled.AutoAwesome) { onOpenDialog(StudioDialog.ModelSelector) },
        CmdAction("settings", "Pengaturan Studio & API Keys", Icons.Filled.Settings) { onOpenDialog(StudioDialog.Settings(0)) },
        CmdAction("memory", "Manajemen Memori Konteks", Icons.Filled.Memory) { onOpenDialog(StudioDialog.ContextManager) },
        CmdAction("github", "Hubungkan Repository GitHub", Icons.Filled.Source) { onOpenDialog(StudioDialog.GitHubConnector) },
        CmdAction("import", "Impor Percakapan JSON/MD", Icons.Filled.FileUpload) { onOpenDialog(StudioDialog.ImportChat) },
        CmdAction("bookmarks", "Lihat Bookmark", Icons.Filled.Bookmark) { onOpenDialog(StudioDialog.Bookmarks) },
        CmdAction("skin", "Ganti Tema Warna", Icons.Filled.Palette) { onCycleSkin(); onDismiss() },
        CmdAction("zen", "Toggle Mode Zen", Icons.Filled.Fullscreen) { onToggleZen(); onDismiss() },
    )

    val q = query.trim().lowercase()
    val filteredActions = actions.filter { q.isEmpty() || it.label.lowercase().contains(q) }
    val filteredConvs = conversations.filter { q.isEmpty() || it.title.lowercase().contains(q) }.take(8)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 580.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.Search, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Cari perintah atau percakapan…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("command_palette_search"),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }
                HorizontalDivider(color = colors.border)

                LazyColumn(
                    modifier = Modifier.weight(1f).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filteredActions, key = { it.id }) { item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.card,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { item.action() },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(item.icon, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                Text(item.label, style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
                            }
                        }
                    }

                    if (filteredConvs.isNotEmpty()) {
                        item {
                            Text(
                                "Percakapan",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            )
                        }
                        items(filteredConvs, key = { "conv-${it.id}" }) { conv ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.card,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onSelectConversation(conv.id)
                                        onDismiss()
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(conv.title, style = MaterialTheme.typography.bodySmall, color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(StudioFormatUtils.shortModelTag(conv.model), fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp, color = colors.mutedForeground)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ShortcutsDialog(
    onInsertSlashTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 580.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Keyboard, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                        Text("Slash Commands & Tips Studio", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }
                HorizontalDivider(color = colors.border)

                LazyColumn(
                    modifier = Modifier.weight(1f).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(PersonaCatalog.SLASH_PROMPTS, key = { it.command }) { sp ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.card,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    onInsertSlashTemplate(sp.template)
                                    onDismiss()
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(shape = RoundedCornerShape(6.dp), color = colors.primary.copy(alpha = 0.14f)) {
                                    Text(
                                        text = sp.command,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(sp.title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                                    Text(sp.description, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImagePreviewDialog(
    dataBase64: String,
    title: String,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val bmp = remember(dataBase64) {
        runCatching {
            val bytes = Base64.decode(dataBase64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .padding(vertical = 24.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 480.dp)
                            .padding(12.dp),
                    )
                } else {
                    Text("Gambar tidak dapat dirender.", style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground, modifier = Modifier.padding(24.dp))
                }
            }
        }
    }
}
