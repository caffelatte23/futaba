package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.Session
import io.github.caffelatte23.futaba.core.data.SessionStore
import io.github.caffelatte23.futaba.core.data.fakePrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    override suspend fun deviceId(uid: String): String {
        deviceIdCalls++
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

    override suspend fun signIn(idToken: String) = error("unused")

    override suspend fun signOut(token: String) = error("unused")

    override suspend fun sync(
        token: String,
        request: SyncRequest,
    ): SyncResponse {
        requests += token to request
        running++
        maxRunning = maxOf(maxRunning, running)
        try {
            return handler(requests.size, request)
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
class SyncEngineTest {
    private val store = FakeStore()
    private val api = FakeApi()
    private val sessions = SessionStore(fakePrefs()).also { it.save(Session("u1", "a@example.com", "tok1")) }
    private val delays = mutableListOf<Long>()
    private val logs = mutableListOf<String>()

    private fun TestScope.engine() =
        SyncEngine(api, sessions, store, this, wait = {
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
            advanceUntilIdle()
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
            val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
            api.handler = { n, r ->
                gates[n - 1].await()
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
            gates[0].complete(Unit)
            runCurrent()
            // The first run is still sending op 2; syncNow needs a run that starts after its call.
            assertThat(api.requests).hasSize(2)
            assertThat(now.isCompleted).isFalse()
            gates[1].complete(Unit)
            advanceUntilIdle()
            assertThat(now.await()).isTrue()
            assertThat(api.maxRunning).isEqualTo(1)
            // Three requests and one syncNow during the first run became exactly one follow-up run.
            assertThat(store.deviceIdCalls).isEqualTo(2)
            assertThat(api.requests).hasSize(2)
        }

    @Test
    fun backoffGrowsTo5MinutesAndResetsOnSuccess() =
        runTest {
            store.add("u1", purge(1))
            var failures = 12
            api.handler = { _, r -> if (failures-- > 0) throw ApiException.Temporary(503, null, null) else api.ok(r) }
            val engine = engine()
            engine.syncNow()
            advanceUntilIdle()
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
            advanceUntilIdle()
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
            advanceUntilIdle()
            assertThat(delays).containsExactly(600_000L)
        }

    @Test
    fun unauthorizedKeepsDataAndClearsSession() =
        runTest {
            store.add("u1", purge(1))
            api.handler = { _, _ -> throw ApiException.Unauthorized(401, null) }
            assertThat(engine().syncNow()).isFalse()
            advanceUntilIdle()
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
            advanceUntilIdle()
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
}
