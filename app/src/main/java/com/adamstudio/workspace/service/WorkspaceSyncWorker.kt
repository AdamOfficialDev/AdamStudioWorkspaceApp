package com.adamstudio.workspace.service

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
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
            val validIds = dao.getAllOnce().map { it.id }.toSet()
            val payloadDir = File(applicationContext.filesDir, "conversations_data")
            if (payloadDir.exists() && payloadDir.isDirectory) {
                payloadDir.listFiles()?.forEach { f ->
                    val id = f.nameWithoutExtension
                    if (f.isFile && id.isNotBlank() && !validIds.contains(id) && !f.name.endsWith(".tmp")) {
                        f.delete()
                    }
                }
            }
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "adam_workspace_periodic_integrity"
        private const val IMMEDIATE_WORK_NAME = "adam_workspace_immediate_recovery"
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

        fun enqueueImmediateRecovery(context: Context) {
            val request = OneTimeWorkRequestBuilder<WorkspaceSyncWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
