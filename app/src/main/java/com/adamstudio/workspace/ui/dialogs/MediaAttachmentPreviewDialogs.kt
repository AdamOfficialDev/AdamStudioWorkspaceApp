package com.adamstudio.workspace.ui.dialogs

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioCoilPreviewImage
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.GalleryImageItem
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.engawapg.lib.zoomable.rememberZoomState
import net.engawapg.lib.zoomable.zoomable
import kotlin.math.roundToInt

@Composable
fun ImagePreviewDialog(
    dataBase64: String,
    title: String,
    filePath: String? = null,
    galleryItems: List<GalleryImageItem> = emptyList(),
    initialIndex: Int = 0,
    canSaveToWorkspace: Boolean = false,
    fallbackAttachment: Attachment? = null,
    onSaveAttachmentToWorkspace: ((Attachment) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()
    val zoomState = rememberZoomState(maxScale = 6f)

    val effectiveItems = remember(galleryItems, dataBase64, title, filePath, fallbackAttachment) {
        if (galleryItems.isNotEmpty()) {
            galleryItems
        } else {
            listOf(
                GalleryImageItem(
                    id = fallbackAttachment?.id ?: "single_preview",
                    dataBase64 = dataBase64,
                    mimeType = fallbackAttachment?.mimeType ?: "image/png",
                    title = title,
                    subtitle = "Pratinjau gambar • Cubit atau ketuk 2x untuk zoom",
                    filePath = filePath,
                    attachment = fallbackAttachment,
                ),
            )
        }
    }

    var activeIndex by remember(effectiveItems.size, initialIndex) {
        mutableIntStateOf(initialIndex.coerceIn(0, (effectiveItems.size - 1).coerceAtLeast(0)))
    }
    val safeIndex = activeIndex.coerceIn(0, (effectiveItems.size - 1).coerceAtLeast(0))
    val activeItem = effectiveItems[safeIndex]
    val hasSource = activeItem.dataBase64.isNotBlank() || !activeItem.filePath.isNullOrBlank()
    val thumbListState = rememberLazyListState()

    LaunchedEffect(safeIndex) {
        zoomState.reset()
        if (effectiveItems.size > 1) {
            runCatching { thumbListState.animateScrollToItem(safeIndex) }
        }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 600.dp,
        maxHeight = 760.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Fullscreen,
            title = activeItem.title,
            subtitle = activeItem.subtitle ?: "Pratinjau gambar • Cubit atau ketuk 2x untuk zoom",
            accent = colors.primary,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        if (hasSource) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = if (effectiveItems.size > 1) 420.dp else 490.dp)
                    .padding(14.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.background)
                    .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                    .zoomable(zoomState),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = activeItem,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "galleryPreviewStage",
                ) { item ->
                    StudioCoilPreviewImage(
                        dataBase64 = item.dataBase64,
                        filePath = item.filePath,
                        contentDescription = item.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp, max = if (effectiveItems.size > 1) 410.dp else 480.dp)
                            .padding(6.dp),
                    )
                }

                if (!activeItem.badgeLabel.isNullOrBlank() || !activeItem.viewportLabel.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        activeItem.badgeLabel?.takeIf { it.isNotBlank() }?.let { badge ->
                            val badgeColor = when {
                                badge.equals("Before", ignoreCase = true) -> colors.amber
                                badge.equals("After", ignoreCase = true) -> colors.emerald
                                else -> colors.violet
                            }
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = badgeColor.copy(alpha = 0.92f),
                            ) {
                                Text(
                                    text = badge.uppercase(Locale.US),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                        }
                        activeItem.viewportLabel?.takeIf { it.isNotBlank() }?.let { vp ->
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = Color.Black.copy(alpha = 0.72f),
                            ) {
                                Text(
                                    text = vp,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (effectiveItems.size > 1) {
                LazyRow(
                    state = thumbListState,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                ) {
                    itemsIndexed(
                        items = effectiveItems,
                        key = { idx, item -> "${item.id}_$idx" },
                    ) { idx, item ->
                        val isCurrent = idx == safeIndex
                        val barColor = when {
                            item.badgeLabel.equals("Before", ignoreCase = true) -> colors.amber
                            item.badgeLabel.equals("After", ignoreCase = true) -> colors.emerald
                            item.badgeLabel != null -> colors.violet
                            else -> colors.primary
                        }
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.background)
                                .border(
                                    width = if (isCurrent) 2.dp else 1.dp,
                                    color = if (isCurrent) colors.primary else colors.border,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { activeIndex = idx }
                                .testTag("gallery_thumb_$idx"),
                        ) {
                            StudioCoilPreviewImage(
                                dataBase64 = item.dataBase64,
                                filePath = item.filePath,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .background(barColor),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (effectiveItems.size > 1) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val canPrev = safeIndex > 0
                        val canNext = safeIndex < effectiveItems.lastIndex
                        StudioInteractiveSurface(
                            onClick = { if (canPrev) activeIndex -= 1 },
                            enabled = canPrev,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("gallery_prev_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = "Gambar sebelumnya",
                                    tint = if (canPrev) colors.foreground else colors.mutedForeground.copy(alpha = 0.38f),
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.cardElevated,
                            border = BorderStroke(1.dp, colors.border),
                        ) {
                            Text(
                                text = "${safeIndex + 1} / ${effectiveItems.size}",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                            )
                        }

                        StudioInteractiveSurface(
                            onClick = { if (canNext) activeIndex += 1 },
                            enabled = canNext,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("gallery_next_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Gambar berikutnya",
                                    tint = if (canNext) colors.foreground else colors.mutedForeground.copy(alpha = 0.38f),
                                )
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = "Cubit untuk zoom • Ketuk 2x",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val saveAtt = activeItem.attachment
                    if (canSaveToWorkspace && saveAtt != null && onSaveAttachmentToWorkspace != null) {
                        StudioInteractiveSurface(
                            onClick = { onSaveAttachmentToWorkspace(saveAtt) },
                            shape = RoundedCornerShape(50),
                            color = colors.emerald.copy(alpha = 0.13f),
                            borderColor = colors.emerald.copy(alpha = 0.38f),
                            modifier = Modifier.testTag("image_preview_save_workspace"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Save, "Simpan ke Workspace", tint = colors.emerald, modifier = Modifier.size(13.dp))
                                Text(
                                    text = "Simpan",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.emerald,
                                )
                            }
                        }
                    }

                    StudioInteractiveSurface(
                        onClick = { scope.launch { zoomState.reset() } },
                        shape = RoundedCornerShape(50),
                        color = colors.primary.copy(alpha = 0.13f),
                        borderColor = colors.primary.copy(alpha = 0.38f),
                        modifier = Modifier.testTag("image_preview_reset_zoom"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Filled.Refresh, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                            Text(
                                text = "Reset",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "Gambar tidak dapat dirender.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}

@Composable
fun PdfPreviewDialog(
    dataBase64: String,
    title: String,
    filePath: String? = null,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoomState = rememberZoomState(maxScale = 5f)

    var pdfRenderer by remember { mutableStateOf<PdfRenderer?>(null) }
    var fileDescriptor by remember { mutableStateOf<ParcelFileDescriptor?>(null) }
    var tempCacheFile by remember { mutableStateOf<File?>(null) }
    var pageCount by remember { mutableIntStateOf(0) }
    var currentPageIndex by remember { mutableIntStateOf(0) }
    var renderedPageBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(dataBase64, filePath) {
        onDispose {
            runCatching { pdfRenderer?.close() }
            runCatching { fileDescriptor?.close() }
            runCatching { tempCacheFile?.delete() }
            pdfRenderer = null
            fileDescriptor = null
            tempCacheFile = null
        }
    }

    LaunchedEffect(dataBase64, filePath) {
        isLoading = true
        errorMessage = null
        renderedPageBitmap = null
        currentPageIndex = 0
        runCatching { pdfRenderer?.close() }
        runCatching { fileDescriptor?.close() }
        runCatching { tempCacheFile?.delete() }
        pdfRenderer = null
        fileDescriptor = null
        tempCacheFile = null

        val result = withContext(Dispatchers.IO) {
            runCatching {
                val sourceFile = filePath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val targetFile = if (sourceFile != null) {
                    sourceFile
                } else {
                    val bytes = Base64.decode(dataBase64, Base64.DEFAULT)
                    val out = File(context.cacheDir, "pdf_preview_${System.currentTimeMillis()}.pdf")
                    out.writeBytes(bytes)
                    tempCacheFile = out
                    out
                }
                val pfd = ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(pfd)
                pfd to renderer
            }
        }

        result.onSuccess { (pfd, renderer) ->
            fileDescriptor = pfd
            pdfRenderer = renderer
            pageCount = renderer.pageCount
            if (renderer.pageCount <= 0) {
                errorMessage = "Dokumen PDF tidak memiliki halaman."
                isLoading = false
            }
        }.onFailure { err ->
            errorMessage = err.message ?: "Gagal membuka dokumen PDF."
            isLoading = false
        }
    }

    LaunchedEffect(pdfRenderer, currentPageIndex, pageCount) {
        val renderer = pdfRenderer ?: return@LaunchedEffect
        if (pageCount <= 0) return@LaunchedEffect
        val safeIdx = currentPageIndex.coerceIn(0, pageCount - 1)
        isLoading = true
        zoomState.reset()
        val pageResult = withContext(Dispatchers.IO) {
            runCatching {
                renderer.openPage(safeIdx).use { page ->
                    val targetWidth = 1440
                    val scale = (targetWidth.toFloat() / page.width.coerceAtLeast(1)).coerceIn(1.25f, 2.5f)
                    val w = (page.width * scale).roundToInt().coerceIn(320, 2200)
                    val h = (page.height * scale).roundToInt().coerceIn(320, 3000)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
        pageResult.onSuccess { bmp ->
            renderedPageBitmap = bmp
            isLoading = false
        }.onFailure { err ->
            errorMessage = err.message ?: "Gagal merender halaman PDF."
            isLoading = false
        }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 600.dp,
        maxHeight = 720.dp,
        accentColor = colors.amber,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.PictureAsPdf,
            title = title,
            subtitle = if (pageCount > 0) "Dokumen PDF • $pageCount halaman" else "Pratinjau Dokumen PDF",
            accent = colors.amber,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(470.dp)
                .padding(14.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (renderedPageBitmap != null) Color(0xFFF3F4F6) else colors.background)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .zoomable(zoomState),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = renderedPageBitmap
            when {
                errorMessage != null -> {
                    Text(
                        text = errorMessage ?: "PDF gagal dimuat.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.destructive,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                bmp != null -> {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "$title halaman ${currentPageIndex + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                    )
                }
                isLoading -> {
                    CircularProgressIndicator(
                        color = colors.amber,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val canPrev = currentPageIndex > 0 && !isLoading
                val canNext = currentPageIndex < pageCount - 1 && !isLoading
                StudioInteractiveSurface(
                    onClick = { if (canPrev) currentPageIndex -= 1 },
                    enabled = canPrev,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("pdf_prev_page_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = "Halaman sebelumnya",
                            tint = if (canPrev) colors.foreground else colors.mutedForeground.copy(alpha = 0.4f),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    Text(
                        text = if (pageCount > 0) "Hal ${currentPageIndex + 1} / $pageCount" else "Hal - / -",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }

                StudioInteractiveSurface(
                    onClick = { if (canNext) currentPageIndex += 1 },
                    enabled = canNext,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("pdf_next_page_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Halaman berikutnya",
                            tint = if (canNext) colors.foreground else colors.mutedForeground.copy(alpha = 0.4f),
                        )
                    }
                }
            }

            StudioInteractiveSurface(
                onClick = { scope.launch { zoomState.reset() } },
                shape = RoundedCornerShape(50),
                color = colors.amber.copy(alpha = 0.13f),
                borderColor = colors.amber.copy(alpha = 0.38f),
                modifier = Modifier.testTag("pdf_preview_reset_zoom"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Filled.Refresh, null, tint = colors.amber, modifier = Modifier.size(13.dp))
                    Text(
                        text = "Reset",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.amber,
                    )
                }
            }
        }
    }
}
