package com.meetingnotes.app.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.Notifications
import com.meetingnotes.app.data.DEFAULT_BRIEFING_TIME_MINUTES
import com.meetingnotes.app.data.parseBriefingInstant
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Fetches the server's latest briefing shortly after the chosen time and posts
 * one local notification per briefing date. WorkManager timing is inexact: the
 * OS may delay the run because of Doze or battery restrictions.
 */
class DailyBriefingWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as MeetingApp).container
        val settings = container.settings
        if (!settings.isPaired || !settings.briefingEnabled) return Result.success()
        if (settings.deviceKind == "capture") return Result.success()
        val briefing = runCatching { container.api.latestBriefing() }.getOrNull() ?: return Result.success()
        if (briefing.date.isBlank() || briefing.headline.isBlank() || briefing.sections.isEmpty()) {
            return Result.success()
        }
        runCatching { container.dailyBriefingStore.save(settings.localDataOwnerScope, briefing) }
        val generated = parseBriefingInstant(briefing.generatedAt)
        val fresh = generated != null && generated.isAfter(Instant.now().minus(FRESH_WINDOW))
        if (!fresh) return Result.success()
        if (settings.lastBriefingNotifiedDate == briefing.date) return Result.success()
        if (Notifications.briefing(applicationContext, briefing)) {
            settings.lastBriefingNotifiedDate = briefing.date
        }
        return Result.success()
    }

    private companion object {
        val FRESH_WINDOW: Duration = Duration.ofHours(48)
    }
}

object DailyBriefingScheduler {
    private const val WORK_NAME = "daily-briefing"

    /** Milliseconds until the next local occurrence of minutesOfDay (00:00–23:59). */
    fun nextTriggerDelayMillis(now: ZonedDateTime, minutesOfDay: Int): Long {
        val minute = if (minutesOfDay in 0 until 24 * 60) minutesOfDay else DEFAULT_BRIEFING_TIME_MINUTES
        var next = now.toLocalDate().atTime(minute / 60, minute % 60).atZone(now.zone)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next).toMillis().coerceAtLeast(0L)
    }

    fun schedule(context: Context, minutesOfDay: Int = DEFAULT_BRIEFING_TIME_MINUTES) {
        val now = ZonedDateTime.now()
        val request = PeriodicWorkRequestBuilder<DailyBriefingWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(nextTriggerDelayMillis(now, minutesOfDay), TimeUnit.MILLISECONDS)
            .addTag("daily-briefing")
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
