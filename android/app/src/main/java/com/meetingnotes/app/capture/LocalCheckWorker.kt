package com.meetingnotes.app.capture

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.personal.PersonalActions
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** No network constraint. New messages use the same check immediately on the capture thread. */
class LocalCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as MeetingApp
        if (checkNow(app, retry = false)) Result.success() else Result.retry()
    }

    companion object {
        fun checkNow(context: Context, retry: Boolean = true): Boolean {
            val app = context.applicationContext as MeetingApp
            val settings = app.container.settings
            val queue = app.container.captureBuffer
            if (!settings.isPaired) return true
            val done = try {
                queue.processLocal { message ->
                    check(settings.isPaired)
                    PersonalActions.onCaptured(app, listOf(message))
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!done && retry) runCatching {
                val work = OneTimeWorkRequestBuilder<LocalCheckWorker>()
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(app).enqueueUniqueWork("local-chat-check", ExistingWorkPolicy.KEEP, work)
            }.onFailure { queue.markFailure() }
            val state = queue.state.value
            if (state.items.size > state.localPending.size) CaptureUploadScheduler.enqueue(app)
            return done
        }
    }
}
