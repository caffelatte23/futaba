package io.github.caffelatte23.futaba.core.data.sync

import android.util.Log
import io.github.caffelatte23.futaba.core.data.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Instant

/** [rejected] counts ops the server refused (kept locally). [stopped] means the last send hit a permanent error. */
data class SyncStatus(
    val lastSyncedAt: Instant?,
    val rejected: Int,
    val stopped: Boolean = false,
)

private const val TAG = "SyncEngine"
private const val MAX_OPS = 100
private const val BODY_LIMIT = 1_000_000 // server/src/index.ts rejects bigger bodies with 413
private const val ENVELOPE_RESERVE = 1_024 // deviceId, epoch, since and the array brackets
private const val FIRST_BACKOFF_MS = 1_000L
private const val MAX_BACKOFF_MS = 300_000L
private const val MS_PER_SECOND = 1_000L

private val opJson = Json

/** The oldest ops that fit one request; a `label.delete` always travels alone. The first op is always taken. */
@Suppress("ReturnCount")
internal fun takeBatch(ops: List<SyncOp>): List<SyncOp> {
    if (ops.firstOrNull() is SyncOp.LabelDelete) return listOf(ops.first())
    var size = ENVELOPE_RESERVE
    val batch = mutableListOf<SyncOp>()
    var i = 0
    while (i < ops.size && batch.size < MAX_OPS && ops[i] !is SyncOp.LabelDelete) {
        size += opJson.encodeToString(SyncOp.serializer(), ops[i]).toByteArray().size + 1
        if (batch.isNotEmpty() && size > BODY_LIMIT) return batch
        batch += ops[i++]
    }
    return batch
}

/**
 * Sends the outbox of the signed-in user to `/v1/sync` (pull comes later). One run at a time; requests that arrive
 * during a run collapse into a single follow-up run. A temporary failure retries after 1 s, doubling to 5 min.
 * Ops are never renumbered: a lost response resends the same seqs and the server dedupes them.
 */
class SyncEngine(
    private val api: FutabaApi,
    private val sessions: SessionStore,
    private val store: SyncStore,
    private val scope: CoroutineScope,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) {
    private val lock = Any()
    private var running = false
    private var next: CompletableDeferred<Boolean>? = null
    private var retry: Job? = null
    private var backoffMs = 0L
    private val state = MutableStateFlow(SyncStatus(null, 0))
    val status: StateFlow<SyncStatus> = state

    /** Fire and forget. Ignored while a backoff wait is pending: that retry covers it. */
    fun request() {
        enqueue(bypassBackoff = false)
    }

    /** Suspends until a run that started after this call has finished; true when it sent everything. */
    suspend fun syncNow(): Boolean = enqueue(bypassBackoff = true)?.await() ?: false

    private fun enqueue(bypassBackoff: Boolean): CompletableDeferred<Boolean>? =
        synchronized(lock) {
            if (retry != null) {
                if (!bypassBackoff) return null
                retry?.cancel()
                retry = null
            }
            next ?: CompletableDeferred<Boolean>().also {
                next = it
                if (!running) {
                    running = true
                    scope.launch { loop() }
                }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loop() {
        while (true) {
            val waiters =
                synchronized(lock) {
                    next.also {
                        next = null
                        if (it == null) running = false
                    }
                } ?: return
            try {
                waiters.complete(runOnce())
            } catch (e: CancellationException) {
                waiters.cancel()
                synchronized(lock) {
                    running = false
                    next?.cancel()
                    next = null
                }
                throw e
            } catch (e: Exception) {
                log("sync failed: ${e::class.simpleName}")
                waiters.complete(false)
            }
        }
    }

    @Suppress("ReturnCount")
    private suspend fun runOnce(): Boolean {
        val first = sessions.session.value ?: return false
        val uid = first.uid
        val deviceId = store.deviceId(uid)
        state.value = state.value.copy(rejected = store.rejectedCount(uid), stopped = false)
        while (true) {
            // Signing out or in as someone else mid-run ends it: the outbox sent belongs to [uid] only.
            val session = sessions.session.value?.takeIf { it.uid == uid } ?: return false
            val batch = takeBatch(store.pending(uid, MAX_OPS))
            if (batch.isEmpty()) break
            val response =
                try {
                    api.sync(session.token, SyncRequest(deviceId, null, null, batch))
                } catch (e: ApiException.Unauthorized) {
                    log("sync: session rejected (${e.status})")
                    synchronized(lock) { if (sessions.session.value == session) sessions.clear() }
                    return false
                } catch (e: ApiException.Temporary) {
                    return backOff(e.retryAfterSeconds)
                } catch (e: ApiException) {
                    // 400/413/403 for a whole request means a bug, not a state to retry: stop, tell the user.
                    log("sync: stopped on permanent error ${e.status} ${e.code.orEmpty()}")
                    state.value = state.value.copy(stopped = true)
                    return false
                } catch (e: IOException) {
                    log("sync: network error ${e::class.simpleName}")
                    return backOff(null)
                }
            val sent = batch.map { it.seq }.toSet()
            store.acknowledge(uid, response.ackSeq, response.rejected.map { it.seq }.filter { it in sent })
            if (response.ackSeq < batch.first().seq) {
                log("sync: no progress (ackSeq below the batch)")
                return false
            }
        }
        backoffMs = 0
        state.value = SyncStatus(Instant.now(), store.rejectedCount(uid))
        return true
    }

    private fun backOff(retryAfterSeconds: Long?): Boolean {
        backoffMs = if (backoffMs == 0L) FIRST_BACKOFF_MS else minOf(backoffMs * 2, MAX_BACKOFF_MS)
        val delayMs = maxOf(backoffMs, (retryAfterSeconds ?: 0) * MS_PER_SECOND)
        synchronized(lock) {
            // LAZY: [retry] must be set before the body can run, or an immediate dispatcher would leave it stale.
            retry =
                scope.launch(start = CoroutineStart.LAZY) {
                    wait(delayMs)
                    synchronized(lock) { retry = null }
                    request()
                }
            retry?.start()
        }
        return false
    }
}
