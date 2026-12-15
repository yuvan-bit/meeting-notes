package com.meetingnotes.app.capture

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object CaptureUploadScheduler {
    private const val WORK_NAME = "chat-capture-upload"
    private val queued = AtomicBoolean()
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    fun enqueue(context: Context) {
        // 合并短时突发。若上一批正在上传，保留一次后续调度，不取消正在执行的请求。
        if (!queued.compareAndSet(false, true)) return
        val app = context.applicationContext
        handler.postDelayed({
            queued.set(false)
            runCatching { submit(app) }.onFailure {
                (app as? com.meetingnotes.app.MeetingApp)?.container?.captureBuffer?.markFailure()
            }
        }, 500)
    }

    private fun submit(context: Context) {
        val request = OneTimeWorkRequestBuilder<CaptureUploadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("chat-capture")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }
}
