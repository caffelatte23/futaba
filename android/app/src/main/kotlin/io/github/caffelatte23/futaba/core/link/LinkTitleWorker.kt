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
import javax.inject.Inject
import javax.inject.Singleton

private const val KEY_NOTE_ID = "noteId"
private const val KEY_URL = "url"

/** Asks for the title of [url] to be fetched for note [noteId] once the device is online. */
fun interface LinkTitleScheduler {
    fun schedule(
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
suspend fun applyLinkTitle(
    fetcher: LinkTitleFetcher,
    repository: NoteRepository,
    noteId: String,
    url: String,
) {
    @Suppress("InjectDispatcher") // blocking HttpURLConnection; a fixed IO dispatcher needs no injection
    val io = Dispatchers.IO
    val title = withContext(io) { fetcher.fetch(url) } ?: return
    repository.setLinkTitle(noteId, url, title)
}

class LinkTitleWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_NOTE_ID)
        val url = inputData.getString(KEY_URL)
        if (id != null && url != null) {
            val repository =
                EntryPointAccessors
                    .fromApplication<LinkTitleEntryPoint>(
                        applicationContext,
                    ).noteRepository()
            applyLinkTitle(LinkTitleFetcher(), repository, id, url)
        }
        // Success even when nothing was fetched: failures are not retried.
        return Result.success()
    }
}
