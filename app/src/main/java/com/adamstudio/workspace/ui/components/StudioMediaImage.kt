package com.adamstudio.workspace.ui.components

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.adamstudio.workspace.data.model.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object StudioCoilLoaderHolder {
    @Volatile
    private var cachedLoader: ImageLoader? = null

    fun get(context: Context): ImageLoader {
        return cachedLoader ?: synchronized(this) {
            cachedLoader ?: ImageLoader.Builder(context.applicationContext)
                .components {
                    add(SvgDecoder.Factory())
                }
                .crossfade(true)
                .build()
                .also { cachedLoader = it }
        }
    }
}

@Composable
fun StudioCoilAttachmentImage(
    attachment: Attachment,
    contentDescription: String?,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val imageLoader = remember(context) { StudioCoilLoaderHolder.get(context) }

    val modelData by produceState<Any?>(
        initialValue = null,
        key1 = attachment.id,
        key2 = attachment.previewUri,
        key3 = attachment.data,
    ) {
        value = withContext(Dispatchers.IO) {
            val uriFile = attachment.previewUri
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?.takeIf { it.exists() }
            when {
                uriFile != null -> uriFile
                !attachment.data.isNullOrBlank() -> runCatching {
                    Base64.decode(attachment.data, Base64.DEFAULT)
                }.getOrNull()
                else -> null
            }
        }
    }

    AsyncImage(
        model = remember(modelData, attachment.mimeType) {
            ImageRequest.Builder(context)
                .data(modelData)
                .crossfade(160)
                .build()
        },
        imageLoader = imageLoader,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}

@Composable
fun StudioCoilPreviewImage(
    dataBase64: String,
    filePath: String?,
    contentDescription: String?,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val imageLoader = remember(context) { StudioCoilLoaderHolder.get(context) }

    val modelData by produceState<Any?>(
        initialValue = null,
        key1 = dataBase64,
        key2 = filePath,
    ) {
        value = withContext(Dispatchers.IO) {
            when {
                dataBase64.isNotBlank() -> runCatching {
                    Base64.decode(dataBase64, Base64.DEFAULT)
                }.getOrNull()
                !filePath.isNullOrBlank() -> File(filePath).takeIf { it.exists() }
                else -> null
            }
        }
    }

    AsyncImage(
        model = remember(modelData) {
            ImageRequest.Builder(context)
                .data(modelData)
                .crossfade(180)
                .build()
        },
        imageLoader = imageLoader,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}
