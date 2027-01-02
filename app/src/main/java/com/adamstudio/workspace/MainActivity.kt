package com.adamstudio.workspace

import android.animation.ObjectAnimator
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.animation.doOnEnd
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.adamstudio.workspace.di.AppContainer
import com.adamstudio.workspace.ui.screen.AdamStudioRootScreen
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import androidx.compose.runtime.getValue

private const val MAX_IMPORT_DOCUMENT_BYTES = 50L * 1024L * 1024L

private class ImportFileTooLargeException : IllegalStateException(
    "File terlalu besar (maksimal 50 MB)",
)

internal fun readInputStreamUtf8Bounded(input: InputStream, maxBytes: Long = MAX_IMPORT_DOCUMENT_BYTES): String {
    val buffer = ByteArray(16 * 1024)
    val out = ByteArrayOutputStream()
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw ImportFileTooLargeException()
        out.write(buffer, 0, read)
    }
    return String(out.toByteArray(), StandardCharsets.UTF_8)
}

class MainActivity : FragmentActivity() {
    private val viewModel: StudioViewModel by viewModels {
        StudioViewModel.provideFactory(AppContainer.getInstance(application))
    }

    private var pendingImportCallback: ((String) -> Unit)? = null
    private var pendingRestoreBackup = false

    private val pickVisualMediaLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris)
        }
    }

    private val openDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris)
        }
    }

    private val createExportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val bytes = viewModel.pendingExportBytes
        viewModel.pendingExportBytes = null
        if (uri != null && bytes != null) {
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = contentResolver.openOutputStream(uri)
                            ?: error("Tidak dapat membuka file tujuan")
                        stream.use { it.write(bytes) }
                    }
                }
                result.onSuccess {
                    viewModel.showToast("File berhasil disimpan")
                }.onFailure { err ->
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
                        event = "saf_export_fail",
                        message = err.message ?: "Gagal menyimpan file export",
                        throwable = err,
                    )
                    viewModel.showToast(err.message ?: "Gagal menyimpan file")
                }
            }
        }
    }

    private val openSingleImportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) {
            pendingRestoreBackup = false
            pendingImportCallback = null
            return@registerForActivityResult
        }
        val isBackup = pendingRestoreBackup
        val cb = pendingImportCallback
        pendingRestoreBackup = false
        pendingImportCallback = null

        lifecycleScope.launch {
            val readResult = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = contentResolver.openInputStream(uri)
                        ?: error("Gagal membaca file terpilih")
                    stream.use { readInputStreamUtf8Bounded(it) }
                }
            }
            val raw = readResult.getOrElse { err ->
                com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                    feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
                    event = "saf_import_fail",
                    message = err.message ?: "Gagal membaca file impor",
                )
                viewModel.showToast(err.message ?: "Gagal membaca file terpilih")
                return@launch
            }
            if (isBackup) {
                viewModel.importFullBackupJson(raw)
                    .onSuccess { count -> viewModel.showToast("Backup dipulihkan ($count percakapan)") }
                    .onFailure { err -> viewModel.showToast(err.message ?: "File backup tidak valid") }
            } else {
                cb?.invoke(raw)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val isColdLaunch = savedInstanceState == null
        val showLaunchSplash = AppContainer.getInstance(application).consumeShouldShowLaunchSplash(isColdLaunch)

        splashScreen.setOnExitAnimationListener { splashViewProvider ->
            if (!showLaunchSplash) {
                runCatching { splashViewProvider.remove() }
                return@setOnExitAnimationListener
            }
            val fadeOut = ObjectAnimator.ofFloat(splashViewProvider.view, View.ALPHA, 1f, 0f).apply {
                duration = 120L
                interpolator = AccelerateDecelerateInterpolator()
                doOnEnd { runCatching { splashViewProvider.remove() } }
            }
            runCatching { fadeOut.start() }.onFailure {
                runCatching { splashViewProvider.remove() }
            }
        }

        com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
            event = "activity_create",
            message = "MainActivity.onCreate (cold=$isColdLaunch, showSplash=$showLaunchSplash, activeConv=${viewModel.activeConversationId.value ?: "none"})",
            details = mapOf(
                "savedInstanceStateNull" to isColdLaunch.toString(),
                "showLaunchSplash" to showLaunchSplash.toString(),
                "isTaskRoot" to isTaskRoot.toString(),
            ),
        )
        if (isColdLaunch) {
            viewModel.handleIncomingShareIntent(intent)
        }

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            AdamStudioTheme(skin = settings.skin, density = settings.density) {
                AdamStudioRootScreen(
                    viewModel = viewModel,
                    showLaunchOverlayOnStart = showLaunchSplash,
                    onPickVisualMedia = {
                        pickVisualMediaLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                        )
                    },
                    onPickDocuments = {
                        openDocumentsLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "audio/*",
                                "application/ogg",
                                "video/*",
                                "text/*",
                                "application/json",
                            )
                        )
                    },
                    onExportBytes = { suggestedName, bytes ->
                        viewModel.pendingExportBytes = bytes
                        createExportDocumentLauncher.launch(suggestedName)
                    },
                    onPickTextFileForImport = { cb ->
                        pendingRestoreBackup = false
                        pendingImportCallback = cb
                        openSingleImportDocumentLauncher.launch(arrayOf("application/json", "text/*"))
                    },
                    onPickBackupJsonForRestore = {
                        pendingRestoreBackup = true
                        pendingImportCallback = null
                        openSingleImportDocumentLauncher.launch(arrayOf("application/json", "text/*"))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingShareIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
            event = "activity_stop",
            message = "MainActivity.onStop (finishing=$isFinishing, configChange=$isChangingConfigurations)",
            details = mapOf(
                "isFinishing" to isFinishing.toString(),
                "isChangingConfigurations" to isChangingConfigurations.toString(),
            ),
        )
        viewModel.flushActiveStreamCheckpoint()
    }

    override fun onDestroy() {
        com.adamstudio.workspace.data.local.UniversalTracker.shared.info(
            feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
            event = "activity_destroy",
            message = "MainActivity.onDestroy (finishing=$isFinishing, configChange=$isChangingConfigurations)",
            details = mapOf(
                "isFinishing" to isFinishing.toString(),
                "isChangingConfigurations" to isChangingConfigurations.toString(),
            ),
        )
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL || level == TRIM_MEMORY_RUNNING_LOW) {
            com.adamstudio.workspace.data.local.UniversalTracker.shared.warn(
                feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
                event = "trim_memory",
                message = "MainActivity.onTrimMemory level=$level",
                details = mapOf("level" to level.toString()),
            )
        }
    }
}
