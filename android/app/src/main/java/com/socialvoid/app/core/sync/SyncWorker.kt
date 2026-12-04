package com.socialvoid.app.core.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.socialvoid.app.core.data.AccountContext
import com.socialvoid.app.core.data.Repositories
import com.socialvoid.app.core.database.DatabaseProvider
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.session.SessionManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/** Delivers the pending-action queue of one account — even if another account is active. */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val sessions: SessionManager,
    private val prefs: AppPreferences,
    private val databases: DatabaseProvider,
    private val uploader: MediaUploader,
    private val scheduler: SyncScheduler,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val userId = inputData.getString(KEY_USER_ID) ?: return Result.success()
        val active = sessions.current
        val repos = if (active?.userId == userId) {
            active.repos
        } else {
            val saved = prefs.accountsNow().firstOrNull { it.userId == userId && !it.needsReauth } ?: return Result.success()
            Repositories(AccountContext(saved.key, userId, sessions.api(saved.key), databases.get(userId)), uploader)
        }
        val next = try { repos.pending.processDue() } catch (_: Throwable) { return Result.retry() }
        if (next != null) scheduler.schedule(userId, next - System.currentTimeMillis())
        return Result.success()
    }

    companion object {
        const val KEY_USER_ID = "user_id"
    }
}
