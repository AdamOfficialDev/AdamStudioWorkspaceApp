package com.adamstudio.workspace.ui.dialogs

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(UnstableApi::class)
@Composable
fun MediaPreviewDialog(
    dataBase64: String,
    mimeType: String,
    title: String,
    filePath: String?,
    isVideo: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mediaUri by remember(dataBase64, filePath, mimeType) { mutableStateOf<Uri?>(null) }
    var tempFileToClean by remember(dataBase64, filePath, mimeType) { mutableStateOf<File?>(null) }
    var loadError by remember(dataBase64, filePath, mimeType) { mutableStateOf<String?>(null) }
    var playerError by remember(dataBase64, filePath, mimeType) { mutableStateOf<String?>(null) }
    var isSavingMedia by remember { mutableStateOf(false) }

    val resolvedMime = remember(mimeType, isVideo) {
        mimeType.ifBlank { if (isVideo) "video/mp4" else "audio/wav" }
    }
    val resolvedExt = remember(resolvedMime, isVideo) {
        when {
            resolvedMime.contains("wav", ignoreCase = true) -> "wav"
            resolvedMime.contains("ogg", ignoreCase = true) -> "ogg"
            resolvedMime.contains("m4a", ignoreCase = true) -> "m4a"
            resolvedMime.contains("mp4", ignoreCase = true) -> if (isVideo) "mp4" else "m4a"
            resolvedMime.contains("webm", ignoreCase = true) -> "webm"
            resolvedMime.contains("gif", ignoreCase = true) -> "gif"
            resolvedMime.contains("quicktime", ignoreCase = true) || resolvedMime.contains("mov", ignoreCase = true) -> "mov"
            isVideo -> "mp4"
            else -> "mp3"
        }
    }
    val suggestedFileName = remember(title, resolvedExt) {
        val stem = title.substringBefore(" (").trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifBlank { if (isVideo) "remotion_video" else "remotion_audio" }
        if (stem.endsWith(".$resolvedExt", ignoreCase = true)) stem else "$stem.$resolvedExt"
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(resolvedMime),
    ) { destUri ->
        val src = mediaUri
        if (destUri != null && src != null) {
            scope.launch {
                isSavingMedia = true
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(destUri)?.use { out ->
                            openMediaInputStream(context, src)?.use { inp ->
                                inp.copyTo(out)
                            } ?: error("Sumber media tidak terbaca")
                        } ?: error("Gagal membuka tujuan simpan")
                        true
                    }.getOrDefault(false)
                }
                isSavingMedia = false
                Toast.makeText(
                    context,
                    if (ok) "Tersimpan ke $suggestedFileName" else "Gagal menyimpan media",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    LaunchedEffect(dataBase64, filePath, mimeType) {
        loadError = null
        mediaUri = null
        val resolved = withContext(Dispatchers.IO) {
            runCatching {
                val pathTrim = filePath?.trim().orEmpty()
                if (pathTrim.startsWith("content://") || pathTrim.startsWith("file://")) {
                    return@runCatching Uri.parse(pathTrim) to null
                }
                if (pathTrim.isNotBlank()) {
                    val localFile = File(pathTrim)
                    if (localFile.exists() && localFile.canRead()) {
                        return@runCatching Uri.fromFile(localFile) to null
                    }
                }
                if (dataBase64.isBlank()) {
                    error("Data media kosong.")
                }
                val bytes = Base64.decode(dataBase64, Base64.DEFAULT)
                val cacheTmp = File.createTempFile("adam_media_", ".$resolvedExt", context.cacheDir)
                cacheTmp.writeBytes(bytes)
                Uri.fromFile(cacheTmp) to cacheTmp
            }
        }
        resolved.onSuccess { (uri, tmp) ->
            tempFileToClean = tmp
            mediaUri = uri
        }.onFailure { err ->
            loadError = err.message ?: "Gagal memuat media."
        }
    }

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build()
    }

    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(mediaUri, resolvedMime) {
        val uri = mediaUri ?: return@LaunchedEffect
        playerError = null
        if (resolvedMime.contains("gif", ignoreCase = true) || suggestedFileName.endsWith(".gif", ignoreCase = true)) {
            playerError = "Pratinjau GIF animasi tidak diputar di pemutar video, tetapi file utuh siap disimpan atau dibagikan."
            return@LaunchedEffect
        }
        exoPlayer.setMediaItem(MediaItem.fromUri(uri))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = exoPlayer.duration
                if (dur > 0) durationMs = dur
                if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isPlaying = false
                playerError = "Pemutar tidak mendukung codec/format ini (${error.errorCodeName}). Kamu tetap dapat menekan Simpan atau Bagikan."
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    DisposableEffect(tempFileToClean) {
        val tmp = tempFileToClean
        onDispose {
            runCatching { tmp?.delete() }
        }
    }

    LaunchedEffect(exoPlayer, mediaUri) {
        while (mediaUri != null) {
            if (!isScrubbing) {
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            val dur = exoPlayer.duration
            if (dur > 0) durationMs = dur
            delay(200L)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = !isVideo),
    ) {
        Surface(
            modifier = if (isVideo) {
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 24.dp)
                    .widthIn(max = 720.dp)
            } else {
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
            },
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isVideo) Icons.Filled.Videocam else Icons.Filled.Audiotrack,
                                contentDescription = if (isVideo) "Video" else "Audio",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = resolvedMime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("media_preview_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Tutup pemutar media",
                        )
                    }
                }

                when {
                    loadError != null -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = loadError.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                    mediaUri == null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                        }
                    }
                    playerError != null -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = playerError.orEmpty(),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                    isVideo -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(300.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black),
                        ) {
                            AndroidView(
                                factory = { ctx ->
                                    PlayerView(ctx).apply {
                                        player = exoPlayer
                                        useController = true
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                    }
                                },
                                update = { pv ->
                                    if (pv.player !== exoPlayer) pv.player = exoPlayer
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    else -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val effectivePos = if (isScrubbing) scrubPosMs else positionMs
                                val safeDuration = durationMs.coerceAtLeast(1L)
                                Slider(
                                    value = (effectivePos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f),
                                    onValueChange = { fraction ->
                                        isScrubbing = true
                                        scrubPosMs = (fraction * safeDuration).toLong()
                                    },
                                    onValueChangeFinished = {
                                        exoPlayer.seekTo(scrubPosMs)
                                        positionMs = scrubPosMs
                                        isScrubbing = false
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.primary,
                                        activeTrackColor = MaterialTheme.colorScheme.primary,
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("media_preview_seek_slider"),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = formatPlaybackMs(effectivePos),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = if (durationMs > 0) formatPlaybackMs(durationMs) else "--:--",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = {
                                            val target = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                                            exoPlayer.seekTo(target)
                                        },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Replay10,
                                            contentDescription = "Mundur 10 detik",
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    FilledIconButton(
                                        onClick = {
                                            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                                exoPlayer.seekTo(0L)
                                                exoPlayer.play()
                                            } else if (exoPlayer.isPlaying) {
                                                exoPlayer.pause()
                                            } else {
                                                exoPlayer.play()
                                            }
                                        },
                                        shape = CircleShape,
                                        colors = IconButtonDefaults.filledIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary,
                                        ),
                                        modifier = Modifier
                                            .size(54.dp)
                                            .testTag("media_preview_play_pause_button"),
                                    ) {
                                        Icon(
                                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                            contentDescription = if (isPlaying) "Jeda audio" else "Putar audio",
                                            modifier = Modifier.size(28.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (mediaUri != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                val src = mediaUri ?: return@OutlinedButton
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    scope.launch {
                                        isSavingMedia = true
                                        val savedPath = withContext(Dispatchers.IO) {
                                            saveMediaToMediaStore(
                                                context = context,
                                                sourceUri = src,
                                                fileName = suggestedFileName,
                                                mimeType = resolvedMime,
                                                isVideo = isVideo,
                                            )
                                        }
                                        isSavingMedia = false
                                        if (savedPath != null) {
                                            Toast.makeText(
                                                context,
                                                "Tersimpan ke $savedPath",
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Pilih lokasi penyimpanan manual…",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            createDocumentLauncher.launch(suggestedFileName)
                                        }
                                    }
                                } else {
                                    createDocumentLauncher.launch(suggestedFileName)
                                }
                            },
                            enabled = !isSavingMedia,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("media_preview_save_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = "Simpan ke perangkat",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (isSavingMedia) "Menyimpan…" else "Simpan")
                        }

                        IconButton(
                            onClick = { createDocumentLauncher.launch(suggestedFileName) },
                            enabled = !isSavingMedia,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("media_preview_save_as_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FolderOpen,
                                contentDescription = "Simpan ke folder pilihan",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        FilledTonalButton(
                            onClick = {
                                val src = mediaUri ?: return@FilledTonalButton
                                scope.launch {
                                    val shareUri = withContext(Dispatchers.IO) {
                                        resolveShareableUri(context, src, suggestedFileName)
                                    }
                                    if (shareUri == null) {
                                        Toast.makeText(context, "Gagal menyiapkan file untuk dibagikan", Toast.LENGTH_SHORT).show()
                                        return@launch
                                    }
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = resolvedMime
                                        putExtra(Intent.EXTRA_STREAM, shareUri)
                                        putExtra(Intent.EXTRA_SUBJECT, title)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(sendIntent, "Bagikan $title"))
                                }
                            },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("media_preview_share_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = "Bagikan media",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Bagikan")
                        }
                    }
                }
            }
        }
    }
}

private fun openMediaInputStream(context: Context, uri: Uri) =
    if (uri.scheme == "file") {
        uri.path?.let { File(it).inputStream() }
    } else {
        context.contentResolver.openInputStream(uri)
    }

private fun saveMediaToMediaStore(
    context: Context,
    sourceUri: Uri,
    fileName: String,
    mimeType: String,
    isVideo: Boolean,
): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    return runCatching {
        val resolver = context.contentResolver
        val isAudio = !isVideo && mimeType.startsWith("audio/", ignoreCase = true)
        val collection = when {
            isVideo && !mimeType.contains("gif", ignoreCase = true) ->
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            isAudio ->
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else ->
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relPath = when {
            isVideo && !mimeType.contains("gif", ignoreCase = true) -> "${Environment.DIRECTORY_MOVIES}/AdamStudio"
            isAudio -> "${Environment.DIRECTORY_MUSIC}/AdamStudio"
            else -> "${Environment.DIRECTORY_DOWNLOADS}/AdamStudio"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(collection, values) ?: return null
        try {
            resolver.openOutputStream(itemUri)?.use { out ->
                openMediaInputStream(context, sourceUri)?.use { inp ->
                    inp.copyTo(out)
                } ?: error("Sumber media tidak ditemukan")
            } ?: error("Gagal menulis ke MediaStore")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)
            "$relPath/$fileName"
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw t
        }
    }.getOrNull()
}

private fun resolveShareableUri(context: Context, sourceUri: Uri, fileName: String): Uri? {
    return runCatching {
        val authority = "${context.packageName}.fileprovider"
        val file = when (sourceUri.scheme) {
            "file" -> sourceUri.path?.let { File(it) }
            "content" -> {
                if (sourceUri.authority == authority) return@runCatching sourceUri
                val shareDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
                val tmp = File(shareDir, fileName)
                context.contentResolver.openInputStream(sourceUri)?.use { inp ->
                    tmp.outputStream().use { out -> inp.copyTo(out) }
                }
                tmp
            }
            else -> null
        } ?: return@runCatching null
        if (!file.exists()) return@runCatching null
        val safeShareFile = if (file.parentFile?.let { it == context.cacheDir || it.startsWith(context.filesDir) } == true) {
            file
        } else {
            val shareDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
            File(shareDir, fileName).also { dst -> file.copyTo(dst, overwrite = true) }
        }
        FileProvider.getUriForFile(context, authority, safeShareFile)
    }.getOrNull()
}

private fun formatPlaybackMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
}
