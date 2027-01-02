package com.adamstudio.workspace.service

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class WorkspaceSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        AgentForegroundService.ensureChannel(applicationContext)
        val notification = NotificationCompat.Builder(applicationContext, AgentForegroundService.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Sinkronisasi Database Workspace")
            .setContentText("Memverifikasi integritas sesi & cache lokal…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                SYNC_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(SYNC_NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching {
            val db = StudioDatabase.getInstance(applicationContext)
            val dao = db.conversationDao()
            val repo = StudioRepository(dao, applicationContext.filesDir)

            // Recover any conversations left in streaming state after an unexpected process termination
            repo.recoverInterruptedStreams()

            // Prune orphaned external payload files whose sessions were deleted
            val validSafeIds = dao.getAllOnce().map { StudioRepository.safeStorageId(it.id) }.toSet()
            val payloadDir = File(applicationContext.filesDir, "conversations_data")
            if (payloadDir.exists() && payloadDir.isDirectory) {
                payloadDir.listFiles()?.forEach { f ->
                    if (f.isFile && StudioRepository.isOrphanPayloadFileName(f.name, validSafeIds)) {
                        f.delete()
                    }
                }
            }
            Result.success()
        }.getOrElse { err ->
            com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                feature = com.adamstudio.workspace.data.model.TrackerFeature.APP,
                event = "sync_worker_fail",
                message = err.message ?: "WorkspaceSyncWorker gagal menjalankan sinkronisasi.",
                throwable = err,
            )
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "adam_workspace_periodic_integrity"
        private const val SYNC_NOTIFICATION_ID = 4108

        fun schedulePeriodicSync(context: Context) {
            val request = PeriodicWorkRequestBuilder<WorkspaceSyncWorker>(6, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
