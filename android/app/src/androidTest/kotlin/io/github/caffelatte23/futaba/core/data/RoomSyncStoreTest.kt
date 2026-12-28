package io.github.caffelatte23.futaba.core.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.OutboxEntity
import io.github.caffelatte23.futaba.core.data.local.toOutbox
import io.github.caffelatte23.futaba.core.data.sync.RoomSyncStore
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Runs on the device against an in-memory Room database. */
class RoomSyncStoreTest {
    private lateinit var db: FutabaDatabase
    private lateinit var store: RoomSyncStore

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, FutabaDatabase::class.java).build()
        store = RoomSyncStore(db)
    }

    @After
    fun tearDown() = db.close()

    private fun add(
        uid: String,
        count: Int,
    ): List<Long> =
        runBlocking {
            db.dao().addToOutbox((1..count).map { SyncOp.NotePurge(0, "n$it", 1).toOutbox(uid) })
            db
                .dao()
                .outbox(uid)
                .map(OutboxEntity::seq)
                .takeLast(count)
        }

    private fun pending(
        uid: String,
        limit: Int = 1000,
    ) = runBlocking { store.pending(uid, limit).map { it.seq } }

    @Test
    fun pendingIsInSeqOrderWithinTheLimit() {
        val seqs = add("u1", 5)
        assertThat(pending("u1", 3)).containsExactlyElementsIn(seqs.take(3)).inOrder()
        assertThat(pending("u1")).containsExactlyElementsIn(seqs).inOrder()
    }

    @Test
    fun acknowledgeRemovesUpToAckSeqOnly() {
        val seqs = add("u1", 4)
        runBlocking { store.acknowledge("u1", seqs[1], emptyList()) }
        assertThat(pending("u1")).containsExactly(seqs[2], seqs[3]).inOrder()
    }

    @Test
    fun rejectedOpsAreKeptSkippedAndCounted() {
        val seqs = add("u1", 4)
        runBlocking { store.acknowledge("u1", seqs[2], listOf(seqs[1])) }
        assertThat(runBlocking { db.dao().outbox("u1").map { it.seq } }).containsExactly(seqs[1], seqs[3]).inOrder()
        assertThat(pending("u1")).containsExactly(seqs[3])
        assertThat(runBlocking { store.rejectedCount("u1") }).isEqualTo(1)
        // A later ack past the rejected op still keeps it.
        runBlocking { store.acknowledge("u1", seqs[3], emptyList()) }
        assertThat(runBlocking { db.dao().outbox("u1").map { it.seq } }).containsExactly(seqs[1])
    }

    @Test
    fun usersDoNotSeeOrTouchEachOther() {
        val a = add("u1", 2)
        val b = add("u2", 2)
        assertThat(pending("u1")).containsExactlyElementsIn(a).inOrder()
        assertThat(pending("u2")).containsExactlyElementsIn(b).inOrder()
        runBlocking { store.acknowledge("u1", b.last(), listOf(b.first())) }
        assertThat(pending("u2")).containsExactlyElementsIn(b).inOrder()
        assertThat(runBlocking { store.rejectedCount("u2") }).isEqualTo(0)
        assertThat(runBlocking { store.deviceId("u1") }).isNotEqualTo(runBlocking { store.deviceId("u2") })
    }
}
