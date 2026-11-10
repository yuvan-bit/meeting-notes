package com.meetingnotes.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.CoroutineWorker
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.TodoSync
import java.util.concurrent.TimeUnit

class TodoSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as MeetingApp).container
        if (!container.settings.isPaired) return Result.success()
        val result = TodoSync.sync(container.api, container.todoStore)
        return if (result.ok) Result.success() else Result.retry()
    }
}

object TodoSyncScheduler {
    private const val WORK_NAME = "todo-sync"

    fun enqueue(context: Context) {
        val request = OneTimeWorkRequestBuilder<TodoSyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("todo-sync")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
