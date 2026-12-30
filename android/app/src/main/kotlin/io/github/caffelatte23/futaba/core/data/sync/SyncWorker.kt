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

enum class SyncWorkResult { Done, Retry }

/** Only [SyncOutcome.Retry] is worth another attempt; the outcome is that of this call's own run. */
suspend fun runSyncWork(engine: SyncEngine): SyncWorkResult =
    if (engine.syncNowOutcome() == SyncOutcome.Retry) SyncWorkResult.Retry else SyncWorkResult.Done

/** Set once at app start (S2), e.g. `{ runSyncWork(engine) }`; null until then. */
object SyncWork {
    @Volatile
    var run: (suspend () -> SyncWorkResult)? = null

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
    // A retry waits for WorkManager's own backoff; the engine's retry timer also covers temporary failures.
    override suspend fun doWork(): Result =
        if (SyncWork.run?.invoke() == SyncWorkResult.Done) Result.success() else Result.retry()
}
