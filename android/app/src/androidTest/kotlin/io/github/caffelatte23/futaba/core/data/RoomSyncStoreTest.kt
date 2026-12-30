package io.github.caffelatte23.futaba.core.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.NoteEntity
import io.github.caffelatte23.futaba.core.data.local.OutboxEntity
import io.github.caffelatte23.futaba.core.data.local.toOutbox
import io.github.caffelatte23.futaba.core.data.sync.RoomSyncStore
import io.github.caffelatte23.futaba.core.data.sync.SeenIds
import io.github.caffelatte23.futaba.core.data.sync.SyncCursor
import io.github.caffelatte23.futaba.core.data.sync.SyncLabel
import io.github.caffelatte23.futaba.core.data.sync.SyncNote
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.data.sync.SyncResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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

    private fun page(
        rev: Long,
        notes: List<SyncNote> = emptyList(),
        labels: List<SyncLabel> = emptyList(),
        epoch: String = "e",
    ) = SyncResponse(false, 0, emptyList(), epoch, rev, false, notes, labels)

    private fun serverNote(
        id: String,
        text: String,
    ) = SyncNote(id, text = text, createdAt = 1, updatedAt = 1)

    private fun row(
        uid: String,
        id: String,
        text: String,
    ) = NoteEntity(uid, id, text, false, 1, 1, null, null, null, "[]")

    private fun setText(
        id: String,
        text: String,
    ) = SyncOp.NotePatch(0, id, buildJsonObject { put("text", JsonPrimitive(text)) }, emptyList(), emptyList())

    private fun texts(uid: String) = runBlocking { db.dao().notes(uid).associate { it.id to it.text } }

    private fun apply(
        page: SyncResponse,
        advance: Boolean = true,
        sweep: SeenIds? = null,
        uid: String = "u1",
    ) = runBlocking {
        store.deviceId(uid)
        store.applyPage(uid, page, advance, sweep)
    }

    @Test
    fun pendingOpsAreReappliedOnTheServerRow() {
        runBlocking {
            db.dao().upsertNotes(listOf(row("u1", "a", "mine")))
            db.dao().addToOutbox(listOf(setText("a", "mine").toOutbox("u1")))
        }
        apply(page(5, listOf(serverNote("a", "server"))))
        assertThat(texts("u1")).containsExactly("a", "mine")
    }

    @Test
    fun aWriteAfterTheServerComputedThePageSurvives() {
        // The page was computed before the user edited; the edit's op is still unsent when the page lands.
        runBlocking {
            db.dao().upsertNotes(listOf(row("u1", "a", "old")))
            db.dao().upsertNotes(listOf(row("u1", "a", "edited")))
            db.dao().addToOutbox(listOf(setText("a", "edited").toOutbox("u1")))
        }
        apply(page(5, listOf(serverNote("a", "old"))))
        assertThat(texts("u1")).containsExactly("a", "edited")
    }

    @Test
    fun sinceAdvancesOnlyWhenAsked() {
        apply(page(5), advance = false)
        assertThat(runBlocking { store.cursor("u1") }).isEqualTo(SyncCursor(null, null))
        apply(page(7, epoch = "e2"))
        assertThat(runBlocking { store.cursor("u1") }).isEqualTo(SyncCursor(7, "e2"))
    }

    @Test
    fun restartInvalidatesTheCursorWithoutAdvancing() {
        apply(page(7, epoch = "e2"))
        runBlocking { store.applyPage("u1", page(9), advance = false, sweep = null, restart = true) }
        assertThat(runBlocking { store.cursor("u1") }).isEqualTo(SyncCursor(null, null))
    }

    @Test
    fun fullResyncRemovesOnlyRowsWithoutPendingOps() {
        runBlocking {
            db.dao().upsertNotes(listOf(row("u1", "kept", "k"), row("u1", "sent", "s"), row("u1", "gone", "g")))
            db.dao().upsertNotes(listOf(row("u2", "other", "o")))
            db.dao().addToOutbox(listOf(setText("kept", "k2").toOutbox("u1")))
        }
        val seen = SeenIds().apply { notes += "sent" }
        apply(page(5, listOf(serverNote("sent", "s"))), sweep = seen)
        assertThat(texts("u1").keys).containsExactly("kept", "sent")
        assertThat(texts("u2").keys).containsExactly("other")
    }

    @Test
    fun withoutASweepNothingIsRemoved() {
        runBlocking { db.dao().upsertNotes(listOf(row("u1", "a", "a"))) }
        apply(page(5), advance = false, sweep = null)
        assertThat(texts("u1").keys).containsExactly("a")
    }

    @Test
    fun aPurgedNoteIsRemovedEvenWithAPendingRestore() {
        runBlocking {
            db.dao().upsertNotes(listOf(row("u1", "a", "a")))
            val restore =
                SyncOp.NotePatch(0, "a", buildJsonObject { put("deletedAt", JsonNull) }, emptyList(), emptyList())
            db.dao().addToOutbox(listOf(restore.toOutbox("u1")))
        }
        apply(page(5, listOf(SyncNote("a", purged = true))))
        assertThat(texts("u1")).isEmpty()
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
