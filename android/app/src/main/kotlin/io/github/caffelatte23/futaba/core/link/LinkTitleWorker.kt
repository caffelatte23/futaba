package io.github.caffelatte23.futaba.core.link

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.caffelatte23.futaba.core.data.NoteRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

private const val KEY_NOTE_ID = "noteId"
private const val KEY_UID = "uid"
private const val LINK_TARGET_WAIT_MS = 15_000L
private const val KEY_URL = "url"

/** Asks for the title of [url] to be fetched for note [noteId] once the device is online. */
fun interface LinkTitleScheduler {
    fun schedule(
        uid: String,
        noteId: String,
        url: String,
    )
}

@Singleton
class WorkLinkTitleScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : LinkTitleScheduler {
        override fun schedule(
            uid: String,
            noteId: String,
            url: String,
        ) {
            // A newer URL for the same note replaces the queued fetch of the older one.
            val request =
                OneTimeWorkRequestBuilder<LinkTitleWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInputData(
                        Data
                            .Builder()
                            .putString(KEY_UID, uid)
                            .putString(KEY_NOTE_ID, noteId)
                            .putString(KEY_URL, url)
                            .build(),
                    ).build()
            WorkManager
                .getInstance(
                    context,
                ).enqueueUniqueWork("link-title-$noteId", ExistingWorkPolicy.REPLACE, request)
        }
    }

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface LinkTitleEntryPoint {
    fun noteRepository(): NoteRepository
}

/** Fetches [url]'s title and stores it on the note. A failed fetch writes nothing. */
@Suppress("LongParameterList") // all inputs are distinct; a holder type would only add indirection
suspend fun applyLinkTitle(
    fetch: (String) -> String?,
    repository: NoteRepository,
    uid: String,
    noteId: String,
    url: String,
    waitMs: Long = LINK_TARGET_WAIT_MS,
) {
    // Pending writes may never sync offline, so the wait is bounded; on timeout nothing is fetched.
    val target = withTimeoutOrNull(waitMs) { repository.linkTarget(uid, noteId) }
    if (target != url) return
    @Suppress("InjectDispatcher") // blocking HttpURLConnection; a fixed IO dispatcher needs no injection
    val io = Dispatchers.IO
    val title = withContext(io) { fetch(url) } ?: return
    repository.setLinkTitle(uid, noteId, url, title)
}

class LinkTitleWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val uid = inputData.getString(KEY_UID)
        val id = inputData.getString(KEY_NOTE_ID)
        val url = inputData.getString(KEY_URL)
        if (uid != null && id != null && url != null) {
            val repository =
                EntryPointAccessors
                    .fromApplication<LinkTitleEntryPoint>(
                        applicationContext,
                    ).noteRepository()
            applyLinkTitle(LinkTitleFetcher()::fetch, repository, uid, id, url)
        }
        // Success even when nothing was fetched: failures are not retried.
        return Result.success()
    }
}
