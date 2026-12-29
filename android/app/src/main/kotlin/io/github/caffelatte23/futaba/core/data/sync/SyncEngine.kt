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

/** [rejected] counts ops that stay unsent (refused by the server or too big for any request). */
data class SyncStatus(
    val lastSyncedAt: Instant?,
    val rejected: Int,
    val stopped: Boolean = false,
)

private const val TAG = "SyncEngine"
private const val MAX_OPS = 100
private const val BODY_LIMIT = 1_000_000 // server/src/index.ts rejects bigger bodies with 413
private const val ENVELOPE_RESERVE = 1_024 // deviceId, epoch, since and the array brackets
private const val MAX_OP_BYTES = BODY_LIMIT - ENVELOPE_RESERVE
private const val FIRST_BACKOFF_MS = 1_000L
private const val MAX_BACKOFF_MS = 300_000L
private const val MS_PER_SECOND = 1_000L

private val opJson = Json

/** The bytes [op] adds to a request, with its comma. */
internal fun opBytes(op: SyncOp) = opJson.encodeToString(SyncOp.serializer(), op).toByteArray().size + 1

/**
 * The oldest ops that fit one request; a `label.delete` always travels alone. Every op is measured, the first
 * included, so an op bigger than [MAX_OP_BYTES] never gets in (the engine sets those aside first).
 */
internal fun takeBatch(ops: List<SyncOp>): List<SyncOp> {
    if (ops.firstOrNull() is SyncOp.LabelDelete) return listOf(ops.first())
    var size = 0
    return ops
        .takeWhile { op ->
            size += opBytes(op)
            op !is SyncOp.LabelDelete && size <= MAX_OP_BYTES
        }.take(MAX_OPS)
}

/**
 * Sends the outbox of the signed-in user to `/v1/sync` (pull comes later). One run at a time; requests that arrive
 * during a run collapse into a single follow-up run. A temporary failure retries after 1 s, doubling to 5 min, and
 * automatic requests wait for that retry; [syncNow] is explicit and does not. Ops are never renumbered: a lost
 * response resends the same seqs and the server dedupes them.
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
    private var again = false // an automatic request arrived: one follow-up run
    private var explicit: CompletableDeferred<Boolean>? = null // syncNow callers waiting for the next run
    private var retry: Job? = null // the only retry timer
    private var retryUid: String? = null
    private var backoffMs = 0L
    private var activeUid: String? = null // loop-only
    private val state = MutableStateFlow(SyncStatus(null, 0))
    val status: StateFlow<SyncStatus> = state

    /** Fire and forget. Ignored while this account's retry timer runs: that retry covers it. */
    fun request() =
        synchronized(lock) {
            again = true
            kick()
        }

    /** Suspends until a run that started after this call has finished; true when it sent everything. */
    @Suppress("RedundantSuspendModifier") // detekt misses the await() suspension
    suspend fun syncNow(): Boolean {
        val done =
            synchronized(lock) {
                val d = explicit ?: CompletableDeferred<Boolean>().also { explicit = it }
                kick()
                d
            }
        return done.await()
    }

    private fun kick() {
        if (!running) {
            running = true
            scope.launch { loop() }
        }
    }

    // Caller holds [lock]. A timer of another account does not hold this one back.
    private fun blocked() = retry != null && retryUid == sessions.session.value?.uid

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loop() {
        while (true) {
            val (go, waiters) =
                synchronized(lock) {
                    val d = explicit
                    val auto = again && !blocked()
                    if (d == null && !auto) {
                        running = false
                    } else {
                        explicit = null
                        again = false
                        retry?.cancel()
                        retry = null
                    }
                    (d != null || auto) to d
                }
            if (!go) return
            try {
                val ok = runOnce()
                waiters?.complete(ok)
            } catch (e: CancellationException) {
                waiters?.cancel()
                synchronized(lock) {
                    running = false
                    explicit?.cancel()
                    explicit = null
                }
                throw e
            } catch (e: Exception) {
                log("sync failed: ${e::class.simpleName}")
                waiters?.complete(false)
            }
        }
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod", "LoopWithTooManyJumpStatements")
    private suspend fun runOnce(): Boolean {
        val uid = sessions.session.value?.uid ?: return false
        if (uid != activeUid) {
            activeUid = uid
            backoffMs = 0
            state.value = SyncStatus(null, 0)
        }
        val deviceId = store.deviceId(uid)
        state.value = state.value.copy(rejected = store.rejectedCount(uid), stopped = false)
        while (true) {
            // Signing out or in as someone else mid-run ends it: the outbox sent belongs to [uid] only.
            val session = sessions.session.value?.takeIf { it.uid == uid } ?: return false
            val (tooBig, sendable) = store.pending(uid, MAX_OPS).partition { opBytes(it) > MAX_OP_BYTES }
            if (tooBig.isNotEmpty()) {
                // No request can carry these: keep them marked so they never block the ops behind them.
                log("sync: ${tooBig.size} op(s) too large for any request, kept")
                store.acknowledge(uid, 0, tooBig.map { it.seq })
                state.value = state.value.copy(rejected = store.rejectedCount(uid))
                continue
            }
            val batch = takeBatch(sendable)
            if (batch.isEmpty()) break
            val response =
                try {
                    api.sync(session.token, SyncRequest(deviceId, null, null, batch))
                } catch (e: ApiException.Unauthorized) {
                    log("sync: session rejected (${e.status})")
                    sessions.clearIf(session)
                    return false
                } catch (e: ApiException.Temporary) {
                    return backOff(uid, e.retryAfterSeconds)
                } catch (e: ApiException) {
                    // 400/413/403 for a whole request means a bug, not a state to retry: stop, tell the user.
                    log("sync: stopped on permanent error ${e.status} ${e.code.orEmpty()}")
                    state.value = state.value.copy(stopped = true)
                    return false
                } catch (e: IOException) {
                    log("sync: network error ${e::class.simpleName}")
                    return backOff(uid, null)
                }
            val sent = batch.map { it.seq }.toSet()
            val rejected = response.rejected.map { it.seq }.filter { it in sent }
            store.acknowledge(uid, response.ackSeq, rejected)
            if (rejected.isNotEmpty()) state.value = state.value.copy(rejected = store.rejectedCount(uid))
            // ackSeq moves only for accepted ops; a fully rejected batch leaves it behind but is still progress.
            if (response.ackSeq < batch.first().seq && rejected.isEmpty()) {
                log("sync: no progress (ackSeq below the batch)")
                return false
            }
        }
        backoffMs = 0
        state.value = SyncStatus(Instant.now(), store.rejectedCount(uid))
        return true
    }

    private fun backOff(
        uid: String,
        retryAfterSeconds: Long?,
    ): Boolean {
        backoffMs = if (backoffMs == 0L) FIRST_BACKOFF_MS else minOf(backoffMs * 2, MAX_BACKOFF_MS)
        val delayMs = maxOf(backoffMs, (retryAfterSeconds ?: 0) * MS_PER_SECOND)
        synchronized(lock) {
            retry?.cancel()
            // LAZY: [retry] must be set before the body can run, or an immediate dispatcher would leave it stale.
            val timer =
                scope.launch(start = CoroutineStart.LAZY) {
                    wait(delayMs)
                    synchronized(lock) {
                        retry = null
                        again = true
                        kick()
                    }
                }
            retry = timer
            retryUid = uid
            timer.start()
        }
        return false
    }
}
