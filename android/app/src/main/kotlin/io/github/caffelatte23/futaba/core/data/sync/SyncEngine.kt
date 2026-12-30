package io.github.caffelatte23.futaba.core.data.sync

import android.util.Log
import io.github.caffelatte23.futaba.core.data.Session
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

/** How a run ended: [Retry] is worth another attempt; [Terminal] (no session, rejected session, bug) is not. */
enum class SyncOutcome { Sent, Retry, Terminal }

/** [rejected] counts ops that stay unsent (refused by the server or too big for any request). */
data class SyncStatus(
    val lastSyncedAt: Instant?,
    val rejected: Int,
    val stopped: Boolean = false,
)

private const val TAG = "SyncEngine"
private const val MAX_OPS = 100
private const val BODY_LIMIT = 1_000_000 // server/src/index.ts rejects bigger bodies with 413
private const val FIRST_BACKOFF_MS = 1_000L
private const val MAX_BACKOFF_MS = 300_000L
private const val MS_PER_SECOND = 1_000L

private val opJson = Json

/** The bytes [op] adds to a request's `ops` array, without a separator. */
internal fun opBytes(op: SyncOp) = opJson.encodeToString(SyncOp.serializer(), op).toByteArray().size

/** A request with no ops: what every batch costs before its first op. */
internal fun envelopeBytes(deviceId: String) =
    opJson.encodeToString(SyncRequest.serializer(), SyncRequest(deviceId, null, null, emptyList())).toByteArray().size

/** True when a request carrying only [op] is within the server's body limit. */
internal fun fitsAlone(
    op: SyncOp,
    envelope: Int,
) = envelope + opBytes(op) <= BODY_LIMIT

/**
 * The oldest ops whose whole request (measured exactly, commas included) stays within the server's body limit; a
 * `label.delete` always travels alone. An op that does not fit even alone yields an empty batch: the engine sets
 * those aside before batching.
 */
internal fun takeBatch(
    ops: List<SyncOp>,
    envelope: Int,
): List<SyncOp> {
    if (ops.firstOrNull() is SyncOp.LabelDelete) return listOf(ops.first())
    var size = envelope - 1 // the first op needs no comma
    return ops
        .takeWhile { op ->
            size += opBytes(op) + 1
            op !is SyncOp.LabelDelete && size <= BODY_LIMIT
        }.take(MAX_OPS)
}

/**
 * Sends the outbox of the signed-in user to `/v1/sync`, then pulls the server's changes into Room. One run at a
 * time; requests that arrive
 * during a run collapse into a single follow-up run. A temporary failure retries after 1 s, doubling to 5 min, and
 * automatic requests wait for that retry; [syncNow] is explicit and does not. Ops are never renumbered: a lost
 * response resends the same seqs and the server dedupes them.
 */
@Suppress("TooManyFunctions") // one run loop: push, pull, retry timer and status share the lock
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
    private var explicit: CompletableDeferred<SyncOutcome>? = null // syncNow callers waiting for the next run
    private var loopJob: Job? = null
    private var terminal = false // the last run failed for a reason retrying cannot change; the loop reads it at once
    private var retry: Job? = null // the only retry timer
    private var retryUid: String? = null
    private var backoffMs = 0L
    private var owner: String? = sessions.session.value?.uid // whose status [state] describes
    private val state = MutableStateFlow(SyncStatus(null, 0))
    val status: StateFlow<SyncStatus> = state

    init {
        // A different account (or none) must not see the previous account's status, even before its first run.
        scope.launch {
            sessions.session.collect { session ->
                synchronized(lock) { if (session?.uid != owner) reset(session?.uid) }
            }
        }
    }

    // Caller holds [lock].
    private fun reset(uid: String?) {
        owner = uid
        backoffMs = 0 // a new account does not inherit the previous one's delay
        retry?.cancel() // nor the previous one's retry timer
        retry = null
        retryUid = null
        state.value = SyncStatus(null, 0)
    }

    // Publishes only for the account the status describes; a late response of a previous account is dropped.
    private fun publish(
        uid: String,
        change: (SyncStatus) -> SyncStatus,
    ) = synchronized(lock) {
        if (owner == uid && sessions.session.value?.uid == uid) state.value = change(state.value)
    }

    /** Fire and forget. Ignored while this account's retry timer runs: that retry covers it. */
    fun request() =
        synchronized(lock) {
            again = true
            kick()
        }

    /** Suspends until a run that started after this call has finished; true when it sent everything. */
    suspend fun syncNow(): Boolean = syncNowOutcome() == SyncOutcome.Sent

    /** Like [syncNow], but says why a run failed, as seen by the run that answered this call. */
    @Suppress("RedundantSuspendModifier") // detekt misses the await() suspension
    suspend fun syncNowOutcome(): SyncOutcome {
        val done =
            synchronized(lock) {
                val d = explicit ?: CompletableDeferred<SyncOutcome>().also { explicit = it }
                kick()
                d
            }
        return done.await()
    }

    // Caller holds [lock]. Completion is observed even when the body never starts (scope already cancelled), so a
    // dead loop cannot leave `running` set or syncNow callers waiting.
    private fun kick() {
        if (running) return
        running = true
        val job = scope.launch(start = CoroutineStart.LAZY) { loop() }
        loopJob = job
        job.invokeOnCompletion {
            synchronized(lock) {
                if (loopJob === job) {
                    loopJob = null
                    running = false
                    explicit?.complete(SyncOutcome.Retry)
                    explicit = null
                }
            }
        }
        job.start()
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
                val outcome =
                    if (ok) {
                        SyncOutcome.Sent
                    } else if (terminal) {
                        SyncOutcome.Terminal
                    } else {
                        SyncOutcome.Retry
                    }
                waiters?.complete(outcome)
            } catch (e: CancellationException) {
                waiters?.complete(SyncOutcome.Retry)
                throw e
            } catch (e: Exception) {
                log("sync failed: ${e::class.simpleName}")
                waiters?.complete(SyncOutcome.Retry)
            }
        }
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod", "LoopWithTooManyJumpStatements")
    private suspend fun runOnce(): Boolean {
        terminal = false
        val uid =
            sessions.session.value?.uid ?: run {
                terminal = true
                return false
            }
        synchronized(lock) {
            if (uid != owner) reset(uid)
        }
        val deviceId = store.deviceId(uid)
        val envelope = envelopeBytes(deviceId)
        val known = store.rejectedCount(uid)
        publish(uid) { it.copy(rejected = known, stopped = false) }
        while (true) {
            // Signing out or in as someone else mid-run ends it: the outbox sent belongs to [uid] only.
            val session = sessions.session.value?.takeIf { it.uid == uid } ?: return false
            val (sendable, tooBig) = store.pending(uid, MAX_OPS).partition { fitsAlone(it, envelope) }
            if (tooBig.isNotEmpty()) {
                // No request can carry these (measured exactly): keep them marked so they never block later ops.
                log("sync: ${tooBig.size} op(s) too large for any request, kept")
                store.acknowledge(uid, 0, tooBig.map { it.seq })
                val count = store.rejectedCount(uid)
                publish(uid) { it.copy(rejected = count) }
                continue
            }
            val batch = takeBatch(sendable, envelope)
            if (batch.isEmpty()) break
            val response = send(uid, session, SyncRequest(deviceId, null, null, batch)) ?: return false
            val sent = batch.map { it.seq }.toSet()
            val rejected = response.rejected.map { it.seq }.filter { it in sent }
            store.acknowledge(uid, response.ackSeq, rejected)
            if (rejected.isNotEmpty()) {
                val count = store.rejectedCount(uid)
                publish(uid) { it.copy(rejected = count) }
            }
            // ackSeq moves only for accepted ops; a fully rejected batch leaves it behind but is still progress.
            if (response.ackSeq < batch.first().seq && rejected.isEmpty()) {
                log("sync: no progress (ackSeq below the batch)")
                return false
            }
        }
        if (!pull(uid, deviceId)) return false
        synchronized(lock) { if (owner == uid) backoffMs = 0 }
        val count = store.rejectedCount(uid)
        publish(uid) { SyncStatus(Instant.now(), count) }
        return true
    }

    /**
     * Receives the server's changes page by page. A page is applied only while [uid] is still signed in; a full
     * resync (`full`, which also covers a first pull) removes nothing until its last page and invalidates the stored
     * cursor with its first page, so an interrupted one restarts from zero. False when anything stopped the pull.
     */
    @Suppress("ReturnCount")
    private suspend fun pull(
        uid: String,
        deviceId: String,
    ): Boolean {
        val cursor = store.cursor(uid)
        var since = cursor.since ?: 0 // null would mean "from now": the server then sends nothing
        var epoch = cursor.epoch
        var full = false
        val seen = SeenIds()
        while (true) {
            val session = sessions.session.value?.takeIf { it.uid == uid } ?: return false
            val page = send(uid, session, SyncRequest(deviceId, epoch, since, emptyList())) ?: return false
            // The response may have arrived after a sign-out or account switch: drop it.
            if (sessions.session.value?.uid != uid) return false
            if (page.full) {
                full = true
                seen.clear()
                since = 0 // a full snapshot numbers its revisions from zero, whatever cursor was asked with
            }
            if (full) seen.add(page)
            val last = !page.more
            store.applyPage(uid, page, advance = !full || last, sweep = seen.takeIf { full && last }, restart = full)
            if (last) return true
            if (page.rev <= since) {
                log("sync: pull made no progress")
                return false
            }
            since = page.rev
            epoch = page.epoch
        }
    }

    /** One request; null (after recording why) when the run must end. */
    private suspend fun send(
        uid: String,
        session: Session,
        request: SyncRequest,
    ): SyncResponse? =
        try {
            api.sync(session.token, request)
        } catch (e: ApiException.Unauthorized) {
            log("sync: session rejected (${e.status})")
            sessions.clearIf(session)
            terminal = true
            null
        } catch (e: ApiException.Temporary) {
            backOff(uid, e.retryAfterSeconds)
            null
        } catch (e: ApiException) {
            // 400/413/403 for a whole request means a bug, not a state to retry: stop, tell the user.
            log("sync: stopped on permanent error ${e.status} ${e.code.orEmpty()}")
            publish(uid) { it.copy(stopped = true) }
            terminal = true
            null
        } catch (e: IOException) {
            log("sync: network error ${e::class.simpleName}")
            backOff(uid, null)
            null
        }

    private fun backOff(
        uid: String,
        retryAfterSeconds: Long?,
    ): Boolean {
        synchronized(lock) {
            // A late failure of an account that is no longer the active one starts no timer.
            if (owner != uid || sessions.session.value?.uid != uid) return false
            val next = if (backoffMs == 0L) FIRST_BACKOFF_MS else minOf(backoffMs * 2, MAX_BACKOFF_MS)
            backoffMs = next
            val delayMs = maxOf(next, (retryAfterSeconds ?: 0) * MS_PER_SECOND)
            retry?.cancel()
            // LAZY: [retry] must be set before the body can run, or an immediate dispatcher would leave it stale.
            lateinit var timer: Job
            timer =
                scope.launch(start = CoroutineStart.LAZY) {
                    wait(delayMs)
                    // A timer that was replaced or cancelled may still get here: only the owner may act.
                    synchronized(lock) {
                        if (retry === timer && sessions.session.value?.uid == uid) {
                            retry = null
                            again = true
                            kick()
                        }
                    }
                }
            retry = timer
            retryUid = uid
            timer.invokeOnCompletion { synchronized(lock) { if (retry === timer) retry = null } }
            timer.start()
        }
        return false
    }
}
