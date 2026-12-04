package com.socialvoid.app.core.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules background delivery of queued actions with WorkManager. Work only runs when there is
 * something to send and the device is online — there is deliberately no periodic polling, so the
 * free database can sleep (PRD §4.2).
 */
@Singleton
class SyncScheduler @Inject constructor(@ApplicationContext private val context: Context) {
    private fun name(userId: String) = "sync_$userId"

    fun schedule(userId: String, delayMs: Long = 0) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .setInputData(workDataOf(SyncWorker.KEY_USER_ID to userId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(userId), ExistingWorkPolicy.REPLACE, request)
    }

    fun runNow(userId: String) = schedule(userId, 0)

    fun cancel(userId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(name(userId))
    }
}
