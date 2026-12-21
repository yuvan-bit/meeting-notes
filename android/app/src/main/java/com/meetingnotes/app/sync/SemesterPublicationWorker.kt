package com.meetingnotes.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.meetingnotes.app.MeetingApp
import java.util.concurrent.TimeUnit

class SemesterPublicationWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MeetingApp).container
        return when (recoverConfirmedSemesterPublication(container.settings.isPaired) {
            container.semesterPublicationController()
        }) {
            SemesterPublicationRecoveryResult.FINISHED -> Result.success()
            SemesterPublicationRecoveryResult.RETRY -> Result.retry()
        }
    }
}

object SemesterPublicationScheduler {
    private const val WORK_NAME = "semester-publication-resume"
    private const val RECOVERY_NAME = "semester-publication-recovery"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val manager = WorkManager.getInstance(context.applicationContext)
        // Recovery covers process death between queue commit and scheduling, and KEEP
        // racing a finishing worker. All callers share the Store's engine mutex.
        manager.enqueueUniquePeriodicWork(
            RECOVERY_NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SemesterPublicationWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(RECOVERY_NAME).build(),
        )
        manager.enqueueUniqueWork(
            WORK_NAME, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SemesterPublicationWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(WORK_NAME).build(),
        )
    }
}
