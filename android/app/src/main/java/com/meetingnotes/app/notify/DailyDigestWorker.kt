package com.meetingnotes.app.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.Notifications
import com.meetingnotes.app.data.TodoGroup
import com.meetingnotes.app.data.TodoGrouping
import com.meetingnotes.app.data.TodoSync
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class DailyDigestWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as MeetingApp).container
        val settings = container.settings
        if (!settings.isPaired || !settings.digestEnabled) return Result.success()
        if (settings.deviceKind == "capture") return Result.success()
        runCatching { TodoSync.sync(container.api, container.todoStore) }
        val sections = TodoGrouping.group(container.todoStore.items().filter {
            it.forMe || (it.status == "suggested" && it.assignee == "unknown")
        })
        val byGroup = sections.associateBy { it.group }
        val overdue = byGroup[TodoGroup.OVERDUE]?.items.orEmpty()
        val today = byGroup[TodoGroup.TODAY]?.items.orEmpty()
        val unscheduled = byGroup[TodoGroup.UNSCHEDULED]?.items.orEmpty()
        val suggested = byGroup[TodoGroup.SUGGESTED]?.items.orEmpty()
        if (overdue.isEmpty() && today.isEmpty() && unscheduled.isEmpty() && suggested.isEmpty()) {
            return Result.success()
        }
        val parts = mutableListOf<String>()
        if (overdue.isNotEmpty()) parts += "逾期 ${overdue.size}"
        if (today.isNotEmpty()) parts += "今天 ${today.size}"
        if (unscheduled.isNotEmpty()) parts += "待定 ${unscheduled.size}"
        if (suggested.isNotEmpty()) parts += "待确认 ${suggested.size}"
        val highlights = (overdue.take(2) + today.take(3))
            .joinToString("；") { it.title }
        val text = parts.joinToString(" · ") +
            if (highlights.isNotBlank()) "：$highlights" else ""
        Notifications.todoDigest(applicationContext, text)
        return Result.success()
    }
}

object DailyDigestScheduler {
    private const val WORK_NAME = "todo-digest"

    fun schedule(context: Context) {
        val now = ZonedDateTime.now()
        var next = now.withHour(8).withMinute(30).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val delay = Duration.between(now, next)
        val request = PeriodicWorkRequestBuilder<DailyDigestWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .addTag("todo-digest")
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
