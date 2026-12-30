package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.Session
import io.github.caffelatte23.futaba.core.data.SessionStore
import io.github.caffelatte23.futaba.core.data.fakePrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.IOException

private class FakeStore : SyncStore {
    val ops = mutableListOf<Pair<String, SyncOp>>()
    val rejected = mutableSetOf<Long>()

    fun add(
        uid: String,
        vararg op: SyncOp,
    ) = op.forEach { ops += uid to it }

    fun left(uid: String) = ops.filter { it.first == uid }.map { it.second.seq }

    var deviceIdCalls = 0
    val deviceGates = mutableMapOf<Int, CompletableDeferred<Unit>>() // keyed by call number

    override suspend fun deviceId(uid: String): String {
        deviceGates[++deviceIdCalls]?.await()
        return "dev-$uid"
    }

    override suspend fun pending(
        uid: String,
        limit: Int,
    ) = ops
        .filter { it.first == uid && it.second.seq !in rejected }
        .map { it.second }
        .sortedBy { it.seq }
        .take(limit)

    override suspend fun acknowledge(
        uid: String,
        ackSeq: Long,
        rejected: List<Long>,
    ) {
        this.rejected += rejected
        ops.removeAll { it.first == uid && it.second.seq <= ackSeq && it.second.seq !in this.rejected }
    }

    override suspend fun rejectedCount(uid: String) = ops.count { it.first == uid && it.second.seq in rejected }

    class Applied(
        val uid: String,
        val page: SyncResponse,
        val advance: Boolean,
        val restart: Boolean,
        val sweepNotes: Set<String>?,
        val sweepLabels: Set<String>?,
    )

    val cursors = mutableMapOf<String, SyncCursor>()
    val applied = mutableListOf<Applied>()
    var failApplyOn = 0 // 1-based call number that throws

    override suspend fun cursor(uid: String) = cursors[uid] ?: SyncCursor(null, null)

    override suspend fun applyPage(
        uid: String,
        page: SyncResponse,
        advance: Boolean,
        sweep: SeenIds?,
        restart: Boolean,
    ) {
        if (applied.size + 1 == failApplyOn) throw IOException("disk")
        applied += Applied(uid, page, advance, restart, sweep?.notes?.toSet(), sweep?.labels?.toSet())
        if (advance) {
            cursors[uid] = SyncCursor(page.rev, page.epoch)
        } else if (restart) {
            cursors[uid] = SyncCursor(null, null)
        }
    }
}

private class FakeApi : FutabaApi {
    val requests = mutableListOf<Pair<String, SyncRequest>>()
    var running = 0
    var maxRunning = 0
    var handler: suspend (Int, SyncRequest) -> SyncResponse = { _, r -> ok(r) }

    // Like the Worker: ackSeq moves to the last accepted op and stays put when every op in the batch is rejected.
    var serverSeq = 0L
    val rejectSeqs = mutableSetOf<Long>()

    fun ok(
        r: SyncRequest,
        rejected: List<Long> = emptyList(),
    ): SyncResponse {
        rejectSeqs += rejected
        val fresh = r.ops.filter { it.seq > serverSeq }
        fresh.filter { it.seq !in rejectSeqs }.lastOrNull()?.let { serverSeq = it.seq }
        return response(serverSeq, fresh.filter { it.seq in rejectSeqs }.map { it.seq })
    }

    private fun response(
        ack: Long,
        rejected: List<Long>,
    ) = SyncResponse(
        ackSeq = ack,
        rejected = rejected.map { SyncRejected(it, "too_large") },
        epoch = "e",
        rev = 1,
        more = false,
        notes = emptyList(),
        labels = emptyList(),
    )

    // Pulls (no ops) are recorded apart so that [requests] stays the pushes the older tests count.
    val pulls = mutableListOf<Pair<String, SyncRequest>>()
    var pullHandler: suspend (Int, SyncRequest) -> SyncResponse = { _, _ -> response(serverSeq, emptyList()) }

    @Suppress("LongParameterList") // a test builder with defaults
    fun page(
        rev: Long,
        more: Boolean,
        full: Boolean = false,
        epoch: String = "e",
        notes: List<String> = emptyList(),
        labels: List<String> = emptyList(),
    ) = SyncResponse(
        full = full,
        ackSeq = serverSeq,
        rejected = emptyList(),
        epoch = epoch,
        rev = rev,
        more = more,
        notes = notes.map { SyncNote(it, text = "t") },
        labels = labels.map { SyncLabel(it, name = "l", color = "c") },
    )

    override suspend fun signIn(idToken: String) = error("unused")

    override suspend fun signOut(token: String) = error("unused")

    override suspend fun sync(
        token: String,
        request: SyncRequest,
    ): SyncResponse {
        val pull = request.ops.isEmpty()
        (if (pull) pulls else requests) += token to request
        running++
        maxRunning = maxOf(maxRunning, running)
        try {
            return if (pull) pullHandler(pulls.size, request) else handler(requests.size, request)
        } finally {
            running--
        }
    }
}

private fun purge(seq: Long) = SyncOp.NotePurge(seq, "n$seq", 1)

private fun create(
    seq: Long,
    text: String,
) = SyncOp.NoteCreate(seq, "n$seq", text, false, 1, 1, null, emptyList(), null, null)

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // one fixture (store, api, sessions, virtual time) shared by every engine test
class SyncEngineTest {
    private val store = FakeStore()
    private val api = FakeApi()
    private val sessions = SessionStore(fakePrefs()).also { it.save(Session("u1", "a@example.com", "tok1")) }
    private val delays = mutableListOf<Long>()
    private val logs = mutableListOf<String>()

    private fun TestScope.engine(scope: CoroutineScope = backgroundScope) =
        SyncEngine(api, sessions, store, scope, wait = {
            delays += it
            delay(it)
        }, log = { logs += it })

    @Test
    fun pushesInSeqOrderInChunksOf100() =
        runTest {
            store.add("u1", *(1L..250L).map(::purge).toTypedArray())
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.requests.map { it.second.ops.size }).containsExactly(100, 100, 50).inOrder()
            assertThat(api.requests.flatMap { r -> r.second.ops.map { it.seq } }).isEqualTo((1L..250L).toList())
            assertThat(api.requests.map { it.second.since }.toSet()).containsExactly(null)
            assertThat(api.requests.map { it.first }.toSet()).containsExactly("tok1")
            assertThat(store.left("u1")).isEmpty()
        }

    @Test
    fun batchesStayUnderTheServerBodyLimit() =
        runTest {
            store.add("u1", *(1L..5L).map { create(it, "a".repeat(450_000)) }.toTypedArray())
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.requests.map { it.second.ops.size }).containsExactly(2, 2, 1).inOrder()
            api.requests.forEach {
                assertThat(Json.encodeToString(SyncRequest.serializer(), it.second).toByteArray().size)
                    .isLessThan(1_000_000)
            }
        }

    @Test
    fun labelDeleteIsSentAlone() =
        runTest {
            store.add("u1", purge(1), SyncOp.LabelDelete(2, "l"), purge(3), purge(4), SyncOp.LabelDelete(5, "m"))
            engine().syncNow()
            assertThat(api.requests.map { r -> r.second.ops.map { it.seq } })
                .containsExactly(listOf(1L), listOf(2L), listOf(3L, 4L), listOf(5L))
                .inOrder()
        }

    @Test
    fun lostResponseResendsSameSeq() =
        runTest {
            store.add("u1", purge(1), purge(2))
            api.handler = { n, r -> if (n == 1) throw IOException("lost") else api.ok(r) }
            val engine = engine()
            assertThat(engine.syncNow()).isFalse()
            store.add("u1", purge(3))
            settle()
            assertThat(api.requests.map { r -> r.second.ops.map { it.seq } })
                .containsExactly(listOf(1L, 2L), listOf(1L, 2L, 3L))
                .inOrder()
            assertThat(store.left("u1")).isEmpty()
        }

    @Test
    fun rejectedOpIsKeptAndDoesNotBlock() =
        runTest {
            store.add("u1", purge(1), purge(2), purge(3))
            api.handler = { _, r -> api.ok(r, rejected = listOf(2)) }
            val engine = engine()
            assertThat(engine.syncNow()).isTrue()
            assertThat(store.left("u1")).containsExactly(2L)
            assertThat(engine.status.value.rejected).isEqualTo(1)
            store.add("u1", purge(4))
            engine.syncNow()
            assertThat(
                api.requests
                    .last()
                    .second.ops
                    .map { it.seq },
            ).containsExactly(4L)
            assertThat(store.left("u1")).containsExactly(2L)
        }

    @Test
    fun onlyOneSyncRunsAtATime() =
        runTest {
            store.add("u1", purge(1))
            val send = CompletableDeferred<Unit>()
            val secondRun = CompletableDeferred<Unit>()
            store.deviceGates[2] = secondRun
            api.handler = { n, r ->
                if (n == 1) send.await()
                api.ok(r)
            }
            val engine = engine()
            engine.request()
            runCurrent()
            store.add("u1", purge(2))
            engine.request()
            engine.request()
            val now = async { engine.syncNow() }
            runCurrent()
            assertThat(now.isCompleted).isFalse()
            send.complete(Unit)
            runCurrent()
            // The first run drained op 2; the follow-up run has started and waits in deviceId().
            assertThat(api.requests).hasSize(2)
            assertThat(store.deviceIdCalls).isEqualTo(2)
            assertThat(now.isCompleted).isFalse()
            secondRun.complete(Unit)
            settle()
            assertThat(now.await()).isTrue()
            assertThat(api.maxRunning).isEqualTo(1)
            assertThat(store.deviceIdCalls).isEqualTo(2) // three requests and one syncNow became one follow-up run
        }

    @Test
    fun backoffGrowsTo5MinutesAndResetsOnSuccess() =
        runTest {
            store.add("u1", purge(1))
            var failures = 12
            api.handler = { _, r -> if (failures-- > 0) throw ApiException.Temporary(503, null, null) else api.ok(r) }
            val engine = engine()
            engine.syncNow()
            settle()
            assertThat(delays.take(9))
                .containsExactly(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 128_000L, 256_000L)
                .inOrder()
            assertThat(delays.drop(9)).containsExactly(300_000L, 300_000L, 300_000L)
            assertThat(store.left("u1")).isEmpty()
            delays.clear()
            store.add("u1", purge(2))
            failures = 1
            api.handler = { _, r -> if (failures-- > 0) throw ApiException.Temporary(409, null, null) else api.ok(r) }
            engine.syncNow()
            settle()
            assertThat(delays).containsExactly(1_000L)
        }

    @Test
    fun retryAfterWinsWhenLarger() =
        runTest {
            store.add("u1", purge(1))
            var failed = false
            api.handler = { _, r ->
                if (!failed) {
                    failed = true
                    throw ApiException.Temporary(429, null, 600)
                }
                api.ok(r)
            }
            engine().syncNow()
            settle()
            assertThat(delays).containsExactly(600_000L)
        }

    @Test
    fun unauthorizedKeepsDataAndClearsSession() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ -> throw ApiException.Unauthorized(401, null) }
            assertThat(engine().syncNow()).isFalse()
            settle()
            assertThat(sessions.session.value).isNull()
            assertThat(store.left("u1")).containsExactly(1L)
            assertThat(delays).isEmpty()
            assertThat(api.requests).hasSize(1)
        }

    @Test
    fun signingInAsAnotherUserNeverSendsThePreviousOutbox() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ -> throw ApiException.Unauthorized(401, null) }
            val engine = engine()
            engine.syncNow()
            store.add("u2", purge(2))
            api.handler = { _, r -> api.ok(r) }
            sessions.save(Session("u2", "b@example.com", "tok2"))
            assertThat(engine.syncNow()).isTrue()
            val last = api.requests.last()
            assertThat(last.second.ops.map { it.seq }).containsExactly(2L)
            assertThat(last.second.deviceId).isEqualTo("dev-u2")
            assertThat(last.first).isEqualTo("tok2")
            assertThat(store.left("u1")).containsExactly(1L)
        }

    @Test
    fun badRequestStopsTheBatchWithoutLooping() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ -> throw ApiException.BadRequest(413, null) }
            val engine = engine()
            assertThat(engine.syncNow()).isFalse()
            settle()
            assertThat(api.requests).hasSize(1)
            assertThat(delays).isEmpty()
            assertThat(engine.status.value.stopped).isTrue()
            assertThat(store.left("u1")).containsExactly(1L)
            assertThat(logs.joinToString()).doesNotContain("n1")
        }

    @Test
    fun fullyRejectedBatchIsProgressAndLaterOpsAreSent() =
        runTest {
            api.serverSeq = 9
            api.rejectSeqs += 10
            store.add("u1", SyncOp.LabelDelete(10, "l"), purge(11))
            val engine = engine()
            assertThat(engine.syncNow()).isTrue()
            assertThat(api.requests.map { r -> r.second.ops.map { it.seq } }).containsExactly(listOf(10L), listOf(11L))
            assertThat(store.left("u1")).containsExactly(10L)
            assertThat(engine.status.value.rejected).isEqualTo(1)
        }

    @Test
    fun oversizedOpIsKeptMarkedAndDoesNotBlock() =
        runTest {
            // 500,000 quotes pass the 500 KB text limit but escape to 1,000,000 bytes: no request can carry them.
            store.add("u1", create(1, "\"".repeat(500_000)), purge(2))
            val engine = engine()
            assertThat(engine.syncNow()).isTrue()
            assertThat(api.requests.map { r -> r.second.ops.map { it.seq } }).containsExactly(listOf(2L))
            assertThat(store.left("u1")).containsExactly(1L)
            assertThat(store.rejected).containsExactly(1L)
            assertThat(engine.status.value.rejected).isEqualTo(1)
        }

    @Test
    fun escapingHeavyOpsRespectTheBodyLimitAtTheBoundary() =
        runTest {
            // 495,000 quotes escape to about 990 KB and fit alone; two of 300,000 (600 KB each) never share one.
            store.add(
                "u1",
                create(1, "\"".repeat(495_000)),
                create(2, "\"".repeat(300_000)),
                create(3, "\"".repeat(300_000)),
            )
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.requests.map { r -> r.second.ops.map { it.seq } })
                .containsExactly(listOf(1L), listOf(2L), listOf(3L))
                .inOrder()
            api.requests.forEach {
                assertThat(Json.encodeToString(SyncRequest.serializer(), it.second).toByteArray().size)
                    .isLessThan(1_000_000)
            }
            assertThat(store.rejected).isEmpty()
        }

    @Test
    fun queuedRequestWaitsForTheRetryDeadline() =
        runTest {
            store.add("u1", purge(1))
            val gate = CompletableDeferred<Unit>()
            var calls = 0
            api.handler = { _, r ->
                if (++calls == 1) {
                    gate.await()
                    throw ApiException.Temporary(429, null, 600)
                }
                api.ok(r)
            }
            val engine = engine()
            engine.request()
            runCurrent()
            engine.request() // queued while the first send is in flight
            gate.complete(Unit)
            runCurrent()
            assertThat(api.requests).hasSize(1)
            advanceTimeBy(599_999)
            runCurrent()
            assertThat(api.requests).hasSize(1)
            advanceTimeBy(1)
            runCurrent()
            assertThat(api.requests).hasSize(2)
            assertThat(delays).containsExactly(600_000L)
        }

    @Test
    fun onlyOneRetryTimerExists() =
        runTest {
            store.add("u1", purge(1))
            var calls = 0
            api.handler = { _, r ->
                when (++calls) {
                    1 -> throw ApiException.Temporary(429, null, 600)
                    2 -> throw ApiException.Temporary(503, null, null)
                    else -> api.ok(r)
                }
            }
            val engine = engine()
            assertThat(engine.syncNow()).isFalse() // timer A: 600 s
            assertThat(engine.syncNow()).isFalse() // replaces A with timer B: 2 s
            assertThat(delays).containsExactly(600_000L, 2_000L).inOrder()
            advanceTimeBy(2_000)
            runCurrent()
            assertThat(api.requests).hasSize(3)
            advanceTimeBy(700_000) // timer A would have fired by now
            runCurrent()
            assertThat(api.requests).hasSize(3)
        }

    @Test
    fun statusAndBackoffBelongToTheActiveAccount() =
        runTest {
            store.add("u1", purge(1))
            val engine = engine()
            assertThat(engine.syncNow()).isTrue()
            assertThat(engine.status.value.lastSyncedAt).isNotNull()
            var failures = 3
            store.add("u1", purge(2))
            store.add("u2", purge(3))
            api.handler = { _, r -> if (failures-- > 0) throw ApiException.Temporary(503, null, null) else api.ok(r) }
            engine.syncNow()
            engine.syncNow()
            sessions.save(Session("u2", "b@example.com", "tok2"))
            engine.syncNow()
            assertThat(delays.take(3)).containsExactly(1_000L, 2_000L, 1_000L).inOrder()
            assertThat(engine.status.value.lastSyncedAt).isNull()
        }

    @Test
    fun aLate401DoesNotClearANewSession() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ ->
                sessions.save(Session("u1", "a@example.com", "tok-new"))
                throw ApiException.Unauthorized(401, null)
            }
            engine().syncNow()
            assertThat(sessions.session.value?.token).isEqualTo("tok-new")
        }

    @Test
    fun anOpThatFitsTheServerLimitIsNotRejectedLocally() =
        runTest {
            // 499,500 quotes escape to 999,000 bytes: over the old 1 KB reserve, but the whole request is under 1 MB.
            store.add("u1", create(1, "\"".repeat(499_500)))
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.requests.map { r -> r.second.ops.map { it.seq } }).containsExactly(listOf(1L))
            assertThat(store.rejected).isEmpty()
            assertThat(Json.encodeToString(SyncRequest.serializer(), api.requests.single().second).toByteArray().size)
                .isAtMost(1_000_000)
        }

    @Test
    fun aCancelledTimerReachingItsCallbackCannotClearItsReplacement() =
        runTest {
            store.add("u1", purge(1))
            val gateA = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var waits = 0
            var calls = 0
            api.handler = { _, r ->
                when (++calls) {
                    1 -> throw ApiException.Temporary(429, null, 600)
                    2 -> throw ApiException.Temporary(503, null, null)
                    else -> api.ok(r)
                }
            }
            val engine =
                SyncEngine(
                    api,
                    sessions,
                    store,
                    backgroundScope,
                    wait = { ms ->
                        if (++waits == 1) {
                            // Timer A: cancellation reaches it, but it still gets to its callback later.
                            try {
                                gateA.await()
                            } catch (_: CancellationException) {
                                withContext(NonCancellable) { release.await() }
                            }
                        } else {
                            delay(ms)
                        }
                    },
                    log = { logs += it },
                )
            assertThat(engine.syncNow()).isFalse() // timer A
            runCurrent()
            assertThat(engine.syncNow()).isFalse() // cancels A, installs timer B (2 s)
            release.complete(Unit)
            runCurrent() // A reaches its callback after being replaced
            assertThat(api.requests).hasSize(2)
            engine.request()
            runCurrent()
            assertThat(api.requests).hasSize(2) // still held back by B
            advanceTimeBy(2_000)
            runCurrent()
            assertThat(api.requests).hasSize(3)
        }

    @Test
    fun syncNowReturnsWhenTheScopeIsAlreadyCancelled() =
        runTest {
            val dead = CoroutineScope(StandardTestDispatcher(testScheduler) + Job().apply { cancel() })
            val engine = engine(dead)
            assertThat(withTimeout(1_000) { engine.syncNow() }).isFalse()
            assertThat(withTimeout(1_000) { engine.syncNow() }).isFalse()
        }

    @Test
    fun cancellingTheScopeDuringARunResolvesTheWaiters() =
        runTest {
            store.add("u1", purge(1))
            val gate = CompletableDeferred<Unit>()
            api.handler = { _, r ->
                gate.await()
                api.ok(r)
            }
            val job = Job()
            val engine = engine(CoroutineScope(StandardTestDispatcher(testScheduler) + job))
            val waiter = async { engine.syncNow() }
            runCurrent()
            job.cancel()
            runCurrent()
            assertThat(withTimeout(1_000) { waiter.await() }).isFalse()
        }

    @Test
    fun statusIsClearedWhenTheSessionChanges() =
        runTest {
            store.add("u1", purge(1))
            val engine = engine()
            assertThat(engine.syncNow()).isTrue()
            assertThat(engine.status.value.lastSyncedAt).isNotNull()
            sessions.save(Session("u2", "b@example.com", "tok2"))
            runCurrent()
            assertThat(engine.status.value).isEqualTo(SyncStatus(null, 0))
        }

    @Test
    fun aResponseForThePreviousAccountDoesNotPublishStatus() =
        runTest {
            store.add("u1", purge(1))
            api.rejectSeqs += 1
            val gate = CompletableDeferred<Unit>()
            api.handler = { _, r ->
                gate.await()
                api.ok(r)
            }
            val engine = engine()
            val sync = async { engine.syncNow() }
            runCurrent()
            sessions.save(Session("u2", "b@example.com", "tok2"))
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            sync.await()
            assertThat(engine.status.value).isEqualTo(SyncStatus(null, 0))
        }

    @Test
    fun aFirstPullAsksFromZeroAndSinceAdvancesWithEachAppliedPage() =
        runTest {
            api.pullHandler =
                { n, _ -> if (n == 1) api.page(5, more = true, full = true) else api.page(9, more = false) }
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.pulls.map { it.second.since }).containsExactly(0L, 5L).inOrder()
            assertThat(api.pulls.map { it.second.epoch }).containsExactly(null, "e").inOrder()
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(9, "e"))
        }

    @Test
    fun sinceAdvancesOnlyWithAnAppliedPage() =
        runTest {
            store.cursors["u1"] = SyncCursor(3, "e")
            api.pullHandler = { n, _ -> if (n == 1) api.page(5, more = true) else api.page(9, more = false) }
            store.failApplyOn = 2
            assertThat(engine().syncNow()).isFalse()
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(5, "e"))
            assertThat(api.pulls.map { it.second.since }).containsExactly(3L, 5L).inOrder()
        }

    @Test
    fun aFailedPullKeepsTheCursor() =
        runTest {
            store.cursors["u1"] = SyncCursor(3, "e")
            api.pullHandler = { _, _ -> throw IOException("lost") }
            assertThat(engine().syncNow()).isFalse()
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(3, "e"))
            assertThat(store.applied).isEmpty()
        }

    @Test
    fun epochChangeTriggersAFullResyncThatSweepsOnlyAfterTheLastPage() =
        runTest {
            store.cursors["u1"] = SyncCursor(3, "old")
            api.pullHandler = { n, _ ->
                if (n == 1) {
                    api.page(5, more = true, full = true, epoch = "new", notes = listOf("a"), labels = listOf("x"))
                } else {
                    api.page(9, more = false, epoch = "new", notes = listOf("b"))
                }
            }
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.pulls.map { it.second.epoch }).containsExactly("old", "new").inOrder()
            assertThat(store.applied.map { it.advance }).containsExactly(false, true).inOrder()
            assertThat(store.applied[0].sweepNotes).isNull()
            assertThat(store.applied[1].sweepNotes).containsExactly("a", "b")
            assertThat(store.applied[1].sweepLabels).containsExactly("x")
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(9, "new"))
        }

    @Test
    fun interruptedFullResyncRemovesNothingAndInvalidatesTheOldCursor() =
        runTest {
            store.cursors["u1"] = SyncCursor(3, "old")
            api.pullHandler = { n, _ ->
                if (n ==
                    1
                ) {
                    api.page(5, more = true, full = true, epoch = "new", notes = listOf("a"))
                } else {
                    throw IOException("x")
                }
            }
            assertThat(engine().syncNow()).isFalse()
            assertThat(store.applied.map { it.sweepNotes }).containsExactly(null)
            // The old cursor must not stay valid: the server could come to accept it again.
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(null, null))
        }

    @Test
    fun aSecondFullFlagRestartsTheSeenIds() =
        runTest {
            store.cursors["u1"] = SyncCursor(3, "old")
            api.pullHandler = { n, _ ->
                when (n) {
                    1 -> api.page(5, more = true, full = true, epoch = "n1", notes = listOf("a"))
                    else -> api.page(9, more = false, full = true, epoch = "n2", notes = listOf("b"))
                }
            }
            assertThat(engine().syncNow()).isTrue()
            assertThat(store.applied.last().sweepNotes).containsExactly("b")
        }

    @Test
    fun aPullThatDoesNotProgressStops() =
        runTest {
            store.cursors["u1"] = SyncCursor(5, "e")
            api.pullHandler = { _, _ -> api.page(5, more = true) }
            assertThat(engine().syncNow()).isFalse()
            assertThat(api.pulls).hasSize(1)
        }

    @Test
    fun signOutDuringAPullDropsTheResponse() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.pullHandler = { _, _ ->
                gate.await()
                api.page(5, more = false, notes = listOf("a"))
            }
            val sync = async { engine().syncNow() }
            runCurrent()
            sessions.clear()
            gate.complete(Unit)
            runCurrent()
            assertThat(sync.await()).isFalse()
            assertThat(store.applied).isEmpty()
            assertThat(store.cursors).isEmpty()
        }

    @Test
    fun anAccountSwitchDuringAPullDropsTheResponse() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.pullHandler = { _, _ ->
                gate.await()
                api.page(5, more = false)
            }
            val sync = async { engine().syncNow() }
            runCurrent()
            sessions.save(Session("u2", "b@example.com", "tok2"))
            gate.complete(Unit)
            runCurrent()
            sync.await()
            assertThat(store.applied.filter { it.uid == "u1" }).isEmpty()
        }

    @Test
    fun syncNowDuringARunWaitsForAFreshPull() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val gate2 = CompletableDeferred<Unit>()
            api.pullHandler = { n, _ ->
                if (n == 1) gate.await() else gate2.await()
                api.page(n.toLong(), more = false)
            }
            val engine = engine()
            engine.request()
            runCurrent()
            assertThat(api.pulls).hasSize(1)
            val now = async { engine.syncNow() }
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            assertThat(api.pulls).hasSize(2)
            assertThat(now.isCompleted).isFalse() // the first pull is not the fresh one
            gate2.complete(Unit)
            runCurrent()
            assertThat(now.await()).isTrue()
            assertThat(api.pulls).hasSize(2) // the waiter got a pull that started after its call
            assertThat(store.applied.map { it.page.rev }).containsExactly(1L, 2L).inOrder()
        }

    @Test
    fun aFullResyncStartsItsRevisionsFromZero() =
        runTest {
            store.cursors["u1"] = SyncCursor(1000, "old")
            api.pullHandler = { n, _ ->
                if (n == 1) {
                    api.page(500, more = true, full = true, epoch = "new", notes = listOf("a"))
                } else {
                    api.page(600, more = false, epoch = "new", notes = listOf("b"))
                }
            }
            assertThat(engine().syncNow()).isTrue()
            assertThat(api.pulls.map { it.second.since }).containsExactly(1000L, 500L).inOrder()
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(600, "new"))
            assertThat(store.applied.last().sweepNotes).containsExactly("a", "b")
        }

    @Test
    fun anInterruptedFullResyncRestartsFromZeroNextTime() =
        runTest {
            store.cursors["u1"] = SyncCursor(1000, "e") // the server rolled back to 900, same epoch
            api.pullHandler = { n, _ ->
                when (n) {
                    1 -> api.page(500, more = true, full = true, notes = listOf("a"))
                    2 -> throw IOException("x")
                    else -> api.page(900, more = false, full = true, notes = listOf("a"))
                }
            }
            val engine = engine()
            assertThat(engine.syncNow()).isFalse()
            assertThat(engine.syncNow()).isTrue()
            assertThat(api.pulls.map { it.second.since }).containsExactly(1000L, 500L, 0L).inOrder()
            assertThat(
                api.pulls
                    .last()
                    .second.epoch,
            ).isNull()
            assertThat(store.cursors["u1"]).isEqualTo(SyncCursor(900, "e"))
        }

    @Test
    fun aLateFailureOfThePreviousAccountStartsNoRetryForTheNewOne() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.pullHandler = { _, _ ->
                gate.await()
                throw IOException("late")
            }
            val sync = async { engine().syncNow() }
            runCurrent()
            sessions.save(Session("u2", "b@example.com", "tok2"))
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            sync.await()
            settle()
            assertThat(delays).isEmpty()
            assertThat(api.pulls).hasSize(1)
        }

    @Test
    fun switchingAccountCancelsTheRetryTimer() =
        runTest {
            api.pullHandler = { _, _ -> throw IOException("x") }
            engine().syncNow()
            assertThat(api.pulls).hasSize(1)
            sessions.save(Session("u2", "b@example.com", "tok2"))
            runCurrent()
            settle()
            assertThat(api.pulls).hasSize(1) // the timer of u1 did not sync u2
        }

    @Test
    fun aPullBacksOffLikeAPush() =
        runTest {
            api.pullHandler = { _, _ -> throw ApiException.Temporary(503, null, null) }
            assertThat(engine().syncNow()).isFalse()
            assertThat(delays).containsExactly(1_000L)
        }
}

// Engine tasks run in backgroundScope, which advanceUntilIdle ignores: move virtual time past every backoff.
@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.settle() {
    advanceTimeBy(10_000_000)
    runCurrent()
}

class SyncEngineOutcomeTest {
    private val store = FakeStore()
    private val api = FakeApi()
    private val sessions = SessionStore(fakePrefs()).also { it.save(Session("u1", "a@example.com", "tok1")) }

    private fun TestScope.outcomeEngine() = SyncEngine(api, sessions, store, backgroundScope, log = {})

    @Test
    fun sentEverythingIsSent() = runTest { assertThat(outcomeEngine().syncNowOutcome()).isEqualTo(SyncOutcome.Sent) }

    @Test
    fun noSessionIsTerminal() =
        runTest {
            sessions.clearIf(sessions.session.value!!)
            assertThat(outcomeEngine().syncNowOutcome()).isEqualTo(SyncOutcome.Terminal)
        }

    @Test
    fun rejectedSessionIsTerminal() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ -> throw ApiException.Unauthorized(401, null) }
            assertThat(outcomeEngine().syncNowOutcome()).isEqualTo(SyncOutcome.Terminal)
        }

    @Test
    fun temporaryFailureIsRetry() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ -> throw ApiException.Temporary(503, null, null) }
            assertThat(outcomeEngine().syncNowOutcome()).isEqualTo(SyncOutcome.Retry)
        }

    @Test
    fun permanentFailureStaysTerminalWhenAQueuedSyncRunsRightAfter() =
        runTest {
            store.add("u1", purge(1))
            val engine = outcomeEngine()
            api.handler = { n, r ->
                if (n == 1) {
                    engine.request() // queued while this run is in flight: it starts as soon as this run ends
                    throw ApiException.BadRequest(413, null)
                }
                api.ok(r)
            }
            assertThat(engine.syncNowOutcome()).isEqualTo(SyncOutcome.Terminal)
        }
}
