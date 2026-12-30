package io.github.caffelatte23.futaba.core.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

private const val WORK_NAME = "sync-outbox"

/** Set once at app start (S2) to run one engine sync; null until then. */
object SyncWork {
    @Volatile
    var run: (suspend () -> Boolean)? = null

    /** One job, only while a network is available; a second request while one is queued changes nothing. */
    fun schedule(context: Context) {
        val request =
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }
}

class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    // The engine backs off by itself; a failed run is retried by WorkManager's own backoff.
    override suspend fun doWork(): Result = if (SyncWork.run?.invoke() == true) Result.success() else Result.retry()
}
