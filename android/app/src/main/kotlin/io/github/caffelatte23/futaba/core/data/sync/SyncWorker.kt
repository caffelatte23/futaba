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

/**
 * Only a temporary failure is worth another attempt: no session, a rejected session and a permanent API error
 * ([stopped]) end the job, since retrying cannot change them.
 */
fun syncWorkResult(
    ok: Boolean,
    signedIn: Boolean,
    stopped: Boolean,
) = if (ok || !signedIn || stopped) SyncWorkResult.Done else SyncWorkResult.Retry

/** One sync for the worker, judged by what [engine] left behind; [signedIn] is read after the run. */
suspend fun runSyncWork(
    engine: SyncEngine,
    signedIn: () -> Boolean,
): SyncWorkResult {
    val ok = engine.syncNow()
    return syncWorkResult(ok, signedIn(), engine.status.value.stopped)
}

/** Set once at app start (S2), e.g. `{ runSyncWork(engine) { sessions.session.value != null } }`; null until then. */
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
