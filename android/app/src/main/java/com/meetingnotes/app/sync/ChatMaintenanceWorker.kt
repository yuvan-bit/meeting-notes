package com.meetingnotes.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.Constraints
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.capture.CaptureUploadScheduler
import com.meetingnotes.app.capture.ChatHealthReporter
import com.meetingnotes.app.data.TodoSync
import java.util.concurrent.TimeUnit

class ChatMaintenanceWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as MeetingApp).container
        if (!container.settings.isPaired) return Result.success()
        if (container.settings.chatCaptureEnabled) {
            CaptureUploadScheduler.enqueue(applicationContext)
            ChatHealthReporter.reportNow(applicationContext)
        }
        val now = System.currentTimeMillis()
        if (now - container.settings.lastSourceSyncAt > 6 * 3600_000L) {
            runCatching { container.chatSources.sync(container.api) }
        }
        val sync = TodoSync.sync(container.api, container.todoStore)
        return if (sync.ok) Result.success() else Result.retry()
    }
}

object ChatMaintenanceScheduler {
    private const val WORK_NAME = "chat-maintenance"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<ChatMaintenanceWorker>(15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .addTag("chat-maintenance")
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
