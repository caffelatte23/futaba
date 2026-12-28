package io.github.caffelatte23.futaba.core.data

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.NoteEntity
import io.github.caffelatte23.futaba.core.data.local.OutboxEntity
import io.github.caffelatte23.futaba.core.data.local.deviceId
import io.github.caffelatte23.futaba.core.data.local.pendingOps
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.domain.filterNotes
import io.github.caffelatte23.futaba.core.link.LinkTitleScheduler
import io.github.caffelatte23.futaba.core.model.NoteFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

private const val TIMEOUT_MS = 15_000L
private const val UID = "u1"

/** Runs on the device against an in-memory Room database. */
class RoomNoteRepositoryTest {
    @Suppress("InjectDispatcher") // test scope; nothing to inject
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val uid = MutableStateFlow<String?>(UID)
    private val links = CopyOnWriteArrayList<Pair<String, String>>()
    private val writes = AtomicInteger()
    private lateinit var db: FutabaDatabase
    private lateinit var repo: RoomNoteRepository

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, FutabaDatabase::class.java).build()
        repo =
            RoomNoteRepository(
                db,
                uid,
                { writes.incrementAndGet() },
                scope,
                LinkTitleScheduler { _, id, url -> links += id to url },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun <T> Flow<T>.await(predicate: (T) -> Boolean): T =
        runBlocking {
            withTimeout(TIMEOUT_MS) { first(predicate) }
        }

    /** Waits until every queued write has run. */
    private fun settle() = runBlocking { withTimeout(TIMEOUT_MS) { repo.linkTarget(UID, "none") } }

    private fun outbox() = runBlocking { db.pendingOps(UID) }

    @Test
    fun addCreatesNoteAndNewLabels() {
        val id = repo.add("案 #アプリ案")

        val notes = repo.notes.await { it.size == 1 && it.single().labelIds.isNotEmpty() }
        val labels = repo.labels.await { it.isNotEmpty() }
        assertThat(notes.map { it.id }).containsExactly(id)
        assertThat(labels.map { it.name }).containsExactly("アプリ案")
        assertThat(notes.single().labelIds).containsExactly(labels.single().id)
        assertThat(outbox().map { it::class.simpleName }).containsExactly("LabelPut", "NoteCreate").inOrder()
    }

    @Test
    fun addReusesExistingLabelCaseInsensitive() {
        repo.add("one #Idea")
        val first = repo.labels.await { it.size == 1 }.single()

        repo.add("two #idea")

        val notes = repo.notes.await { it.size == 2 && it.all { note -> note.labelIds.isNotEmpty() } }
        assertThat(repo.labels.await { true }).hasSize(1)
        assertThat(notes.flatMap { it.labelIds }).containsExactly(first.id, first.id)
    }

    @Test
    fun backToBackAddsShareOneLabel() {
        repo.add("a #Idea")
        repo.add("b #idea")

        val notes = repo.notes.await { it.size == 2 && it.all { note -> note.labelIds.isNotEmpty() } }
        assertThat(repo.labels.await { true }).hasSize(1)
        assertThat(notes.flatMap { it.labelIds }.toSet()).hasSize(1)
    }

    @Test
    fun addResolvesNewLabelNamesTogetherWithHashtags() {
        repo.add("idea #Work", newLabelNames = listOf("work", "Other"))

        val notes = repo.notes.await { it.size == 1 && it.single().labelIds.size == 2 }
        val labels = repo.labels.await { it.size == 2 }
        assertThat(labels.map { it.name.lowercase() }).containsExactly("work", "other")
        assertThat(notes.single().labelIds).containsExactlyElementsIn(labels.map { it.id })
    }

    @Test
    fun addDropsUnknownExtraLabelId() {
        repo.add("x", listOf("bogus"))

        assertThat(
            repo.notes
                .await { it.isNotEmpty() }
                .single()
                .labelIds,
        ).isEmpty()
    }

    @Test
    fun linkTitleIsScheduledStoredAndClearedWithTheUrl() {
        val id = repo.add("memo https://example.com/a")
        repo.notes.await { it.size == 1 }
        assertThat(links.toList()).containsExactly(id to "https://example.com/a")

        runBlocking { repo.setLinkTitle(UID, id, "https://example.com/other", "ignored") }
        runBlocking { repo.setLinkTitle(UID, id, "https://example.com/a", "Title A") }
        val titled = repo.notes.await { it.single().linkTitle != null }.single()
        assertThat(titled.linkUrl).isEqualTo("https://example.com/a")
        assertThat(titled.linkTitle).isEqualTo("Title A")

        repo.updateText(id, "no link now")
        val cleared = repo.notes.await { it.single().text == "no link now" && it.single().linkUrl == null }.single()
        assertThat(cleared.linkTitle).isNull()
    }

    @Test
    fun linkTargetReadsTheLiveNoteOfTheCurrentUser() {
        val id = repo.add("memo https://example.com/a")

        runBlocking {
            assertThat(repo.linkTarget(UID, id)).isEqualTo("https://example.com/a")
            assertThat(repo.linkTarget("someone-else", id)).isNull()
            repo.delete(listOf(id))
            assertThat(repo.linkTarget(UID, id)).isNull()
        }
    }

    @Test
    fun deleteThenRestoreKeepsNote() {
        val id = repo.add("keep me")
        repo.notes.await { it.size == 1 }

        repo.delete(listOf(id))
        val trashed = repo.notes.await { n -> n.single().deletedAt != null }
        assertThat(filterNotes(trashed, NoteFilter.All)).isEmpty()

        repo.restore(listOf(id))
        val restored = repo.notes.await { n -> n.single().deletedAt == null }
        assertThat(filterNotes(restored, NoteFilter.All).map { it.id }).containsExactly(id)
    }

    @Test
    fun restoreRestoresOnlyExistingIds() {
        val id = repo.add("keep")
        repo.delete(listOf(id))
        repo.notes.await { n -> n.singleOrNull()?.deletedAt != null }

        repo.restore(listOf("bogus", id))

        assertThat(repo.notes.await { n -> n.single().deletedAt == null }.map { it.id }).containsExactly(id)
        assertThat(outbox().filterIsInstance<SyncOp.NotePatch>()).hasSize(2)
    }

    @Test
    fun purgeRemovesOnlyOlderThan30Days() {
        val now = Instant.now()
        val old = repo.add("old")
        val recent = repo.add("recent")
        val live = repo.add("live")
        repo.notes.await { it.size == 3 }
        setDeletedAt(old, now.minus(Duration.ofDays(31)))
        setDeletedAt(recent, now.minus(Duration.ofDays(29)))

        runBlocking { repo.purgeTrash(now) }

        assertThat(repo.notes.await { it.size == 2 }.map { it.id }).containsExactly(recent, live)
    }

    @Test
    fun purgeSendsTheDeletedAtItSaw() {
        val now = Instant.now()
        val id = repo.add("old")
        repo.notes.await { it.size == 1 }
        val deletedAt = now.minus(Duration.ofDays(31)).toEpochMilli()
        setDeletedAt(id, Instant.ofEpochMilli(deletedAt))

        runBlocking { repo.purgeTrash(now) }

        val purge = outbox().last() as SyncOp.NotePurge
        assertThat(purge.id).isEqualTo(id)
        assertThat(purge.deletedAt).isEqualTo(deletedAt)
    }

    @Test
    fun updateTextRightAfterSetLabelsKeepsManualLabel() {
        val id = repo.add("t #Foo")
        val manual = runBlocking { repo.createLabel("Manual") }
        repo.setLabels(listOf(id), add = listOf(manual), remove = emptyList())
        repo.updateText(id, "t2 #Foo")

        val note =
            repo.notes
                .await { notes ->
                    notes.singleOrNull()?.let { it.text == "t2 #Foo" && it.labelIds.size == 2 } ==
                        true
                }.single()
        val names =
            repo.labels
                .await { it.size == 2 }
                .filter { it.id in note.labelIds }
                .map { it.name }
        assertThat(names).containsExactly("Foo", "Manual")
    }

    @Test
    fun editTextSendsOnlyChangedLabels() {
        val id = repo.add("t #Foo #Bar")
        val manual = runBlocking { repo.createLabel("Manual") }
        repo.setLabels(listOf(id), add = listOf(manual), remove = emptyList())
        settle()
        val before = outbox().size

        repo.updateText(id, "t #Foo #Baz")
        settle()

        val ops = outbox().drop(before)
        val labelPut = ops.single { it is SyncOp.LabelPut }
        val patch =
            ops.single { it is SyncOp.NotePatch }
                as SyncOp.NotePatch
        val bar = repo.labels.await { it.size == 4 }.first { it.name == "Bar" }
        assertThat(patch.addLabels).containsExactly(labelPut.id)
        assertThat(patch.removeLabels).containsExactly(bar.id)
        assertThat(patch.set.keys).containsExactly("text", "updatedAt")
    }

    @Test
    fun writeAndOutboxRowAreOneTransaction() {
        val id = repo.add("hello")
        repo.notes.await { it.size == 1 }
        // Fail the transaction after both writes happened: neither may remain.
        val failure =
            runCatching {
                runBlocking {
                    db.withTransaction {
                        db.dao().upsertNotes(listOf(entity("x")))
                        db.dao().addToOutbox(listOf(OutboxEntity(uid = UID, noteId = "x", payload = "{}")))
                        error("boom")
                    }
                }
            }
        assertThat(failure.isFailure).isTrue()
        assertThat(repo.notes.await { true }.map { it.id }).containsExactly(id)
        assertThat(outbox()).hasSize(1)
    }

    @Test
    fun seqIsNeverReusedAfterOutboxIsEmptied() {
        repo.add("one")
        settle()
        val first = outbox().single().seq
        runBlocking { db.dao().deleteOutboxUpTo(UID, first) }
        assertThat(outbox()).isEmpty()

        repo.add("two")
        settle()

        assertThat(outbox().single().seq).isGreaterThan(first)
    }

    @Test
    fun rowsOfAnotherUidAreInvisible() {
        repo.add("mine #Old")
        repo.notes.await { it.size == 1 }

        uid.value = "u2"
        assertThat(repo.notes.await { it.isEmpty() }).isEmpty()
        assertThat(repo.labels.await { it.isEmpty() }).isEmpty()
        assertThat(repo.pendingWrites.await { it == 0 }).isEqualTo(0)
        repo.add("new #Fresh")
        val note = repo.notes.await { it.size == 1 && it.single().labelIds.isNotEmpty() }.single()
        assertThat(repo.labels.await { it.isNotEmpty() }.map { it.name }).containsExactly("Fresh")
        assertThat(note.text).isEqualTo("new #Fresh")

        // Signing back in shows the first account's data again: nothing was deleted.
        uid.value = UID
        assertThat(
            repo.notes
                .await { it.isNotEmpty() }
                .single()
                .text,
        ).isEqualTo("mine #Old")
    }

    @Test
    fun writesWithoutUidAreDropped() {
        uid.value = null
        repo.add("nobody")
        uid.value = UID

        assertThat(repo.notes.await { true }).isEmpty()
        assertThat(outbox()).isEmpty()
    }

    @Test
    fun pendingWritesCountsNotesNotOps() {
        val id = repo.add("a #X")
        repo.updateText(id, "a2 #X")
        repo.setPinned(id, true)
        repo.add("b")

        assertThat(repo.pendingWrites.await { it == 2 }).isEqualTo(2)
        assertThat(outbox().size).isGreaterThan(2)
    }

    @Test
    fun deviceIdIsStableAndStoredInTheDatabase() {
        val first = runBlocking { db.deviceId(UID) }

        assertThat(runBlocking { db.deviceId(UID) }).isEqualTo(first)
        assertThat(runBlocking { db.deviceId("u2") }).isNotEqualTo(first)
    }

    @Test
    fun onLocalWriteRunsOncePerChangingOperation() {
        val id = repo.add("a")
        repo.setPinned(id, true)
        repo.setPinned(id, true)
        settle()

        assertThat(writes.get()).isEqualTo(2)
    }

    @Test
    fun deleteLabelDetachesFromNotes() {
        repo.add("idea #foo")
        val label = repo.labels.await { it.size == 1 }.single()
        repo.notes.await { it.size == 1 && label.id in it.single().labelIds }

        repo.deleteLabel(label.id)

        val note = repo.notes.await { n -> n.single().labelIds.isEmpty() }.single()
        assertThat(note.text).isEqualTo("idea #foo")
        assertThat(repo.labels.await { it.isEmpty() }).isEmpty()
    }

    @Test
    fun concurrentCreateLabelReturnsOneId() {
        val ids = runBlocking { listOf(async { repo.createLabel("X") }, async { repo.createLabel("x") }).awaitAll() }

        assertThat(ids.toSet()).hasSize(1)
        assertThat(repo.labels.await { it.isNotEmpty() }.map { it.id }).containsExactly(ids.first())
    }

    @Test
    fun editTextClearsOnlyStoredLinkFields() {
        val id = repo.add("see https://example.com/a")
        runBlocking { repo.setLinkTitle(UID, id, "https://example.com/a", "T") }
        settle()
        val before = outbox().size

        repo.updateText(id, "plain")
        settle()

        val patch = outbox().drop(before).single() as SyncOp.NotePatch
        assertThat(patch.set["linkUrl"]).isEqualTo(JsonNull)
        assertThat(patch.set["linkTitle"]).isEqualTo(JsonNull)
        assertThat(patch.set["text"]).isEqualTo(JsonPrimitive("plain"))
    }

    private fun entity(id: String) = NoteEntity(UID, id, "x", false, 1, 1, null, null, null, "[]")

    private fun setDeletedAt(
        id: String,
        at: Instant,
    ) = runBlocking {
        settle()
        val row = db.dao().notes(UID, listOf(id)).single()
        db.dao().upsertNotes(listOf(row.copy(deletedAt = at.toEpochMilli())))
    }
}
