package io.github.caffelatte23.futaba.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.deviceId
import io.github.caffelatte23.futaba.core.data.local.pendingOps
import io.github.caffelatte23.futaba.core.data.local.toEntity
import io.github.caffelatte23.futaba.core.data.local.toNote
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.domain.filterNotes
import io.github.caffelatte23.futaba.core.link.LinkTitleScheduler
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.NoteFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

private const val TIMEOUT_MS = 15_000L
private const val UID = "u1"

/** Runs on the device against an in-memory Room database. */
@Suppress("LargeClass") // one fixture (database, repository, scope) shared by every repository test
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
        settle()
        assertThat(links.toList()).containsExactly(id to "https://example.com/a")
        val sent = outbox().size

        runBlocking { repo.setLinkTitle(UID, id, "https://example.com/other", "ignored") }
        assertThat(
            repo.notes
                .await { it.size == 1 }
                .single()
                .linkTitle,
        ).isNull()
        assertThat(outbox()).hasSize(sent)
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
        // The real repository path fails at the outbox insert: rows and new labels must roll back with it.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_outbox BEFORE INSERT ON outbox BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )

        repo.add("hello #New")
        settle()

        assertThat(repo.notes.await { true }).isEmpty()
        assertThat(repo.labels.await { true }).isEmpty()
        assertThat(outbox()).isEmpty()
        assertThat(writes.get()).isEqualTo(0)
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

    @Test
    fun textOverTheByteLimitIsRefusedBeforeAnythingIsWritten() {
        val id = repo.add("ok")
        settle()
        val sent = outbox().size
        val over = "あ".repeat(166_667) // fewer characters than the limit, but 500,001 bytes

        assertThrows(NoteTooLargeException::class.java) { repo.add(over) }
        assertThrows(NoteTooLargeException::class.java) { repo.updateText(id, over) }
        settle()

        assertThat(outbox()).hasSize(sent)
        assertThat(
            repo.notes
                .await { true }
                .single()
                .text,
        ).isEqualTo("ok")
        val atLimit = "あ".repeat(166_666) + "aa"
        repo.updateText(id, atLimit)
        assertThat(repo.notes.await { it.single().text == atLimit }).hasSize(1)
    }

    @Test
    fun aCancelledJobDoesNotStopTheQueue() {
        val cancelling = CopyOnWriteArrayList<Boolean>()
        val cancelRepo =
            RoomNoteRepository(
                db,
                uid,
                {},
                scope,
                LinkTitleScheduler { _, _, _ ->
                    if (cancelling.isEmpty()) {
                        cancelling +=
                            true
                        throw CancellationException("job")
                    }
                },
            )
        cancelRepo.add("first https://example.com/a")
        val second = cancelRepo.add("second")

        assertThat(cancelRepo.notes.await { n -> n.any { it.id == second } }.map { it.text }).contains("second")
        assertThat(cancelling).containsExactly(true) // the cancellation really ran
    }

    @Test
    @Suppress("InjectDispatcher") // test scope; nothing to inject
    fun anAlreadyCancelledScopeRejectsCallsInsteadOfQueueingThem() {
        val dead = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { it.cancel() }
        val repo = RoomNoteRepository(db, uid, {}, dead)
        assertThrows(IllegalStateException::class.java) { repo.add("x") }
        runBlocking {
            repo.consumer.join()
            withTimeout(TIMEOUT_MS) {
                assertThat(
                    runCatching { repo.createLabel("x") }.exceptionOrNull(),
                ).isInstanceOf(IllegalStateException::class.java)
            }
        }
    }

    @Test
    @Suppress("InjectDispatcher") // test scope; nothing to inject
    fun afterTheConsumerRanAndTheScopeEndsCallsFailLoudlyAndNeverHang() {
        val own = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ended = RoomNoteRepository(db, uid, {}, own)
        runBlocking {
            withTimeout(TIMEOUT_MS) { ended.createLabel("warm") } // the consumer has provably started and run a job
            own.cancel()
            assertThrows(IllegalStateException::class.java) { ended.add("x") }
            ended.consumer.join()
            withTimeout(TIMEOUT_MS) {
                assertThat(
                    runCatching { ended.createLabel("x") }.exceptionOrNull(),
                ).isInstanceOf(IllegalStateException::class.java)
            }
        }
    }

    @Test
    fun undoOfAnotherAccountOrAfterSignOutIsRefused() {
        repo.add("n #L")
        val label = repo.labels.await { it.size == 1 }.single()
        val deleted = runBlocking { repo.deleteLabelForUndo(label.id) }

        uid.value = "u2"
        assertThat(runCatching { runBlocking { repo.restoreLabel(deleted) } }.isFailure).isTrue()
        uid.value = null
        assertThat(runCatching { runBlocking { repo.restoreLabel(deleted) } }.isFailure).isTrue()
        uid.value = UID

        assertThat(repo.labels.await { true }).isEmpty()
        assertThat(
            repo.notes
                .await { it.isNotEmpty() }
                .single()
                .labelIds,
        ).isEmpty()
    }

    @Test
    fun createLabelCapturedBeforeAnAccountSwitchIsRefused() {
        val gate = CountDownLatch(1)
        val blocking = RoomNoteRepository(db, uid, {}, scope, LinkTitleScheduler { _, _, _ -> gate.await() })
        blocking.add("x https://example.com/a") // holds the queue until the gate opens
        val result =
            runBlocking {
                try {
                    // UNDISPATCHED: createLabel has captured the uid and queued itself before the switch.
                    val pending =
                        async(start = CoroutineStart.UNDISPATCHED) { runCatching { blocking.createLabel("Late") } }
                    uid.value = "u2"
                    gate.countDown()
                    withTimeout(TIMEOUT_MS) { pending.await() }
                } finally {
                    gate.countDown()
                    uid.value = UID
                }
            }

        assertThat(result.isFailure).isTrue()
        assertThat(repo.labels.await { true }).isEmpty()
        assertThat(outbox().filterIsInstance<SyncOp.LabelPut>()).isEmpty()
    }

    @Test
    fun restoreThenPurgeKeepsRestoredNote() {
        val now = Instant.now()
        val id = repo.add("restored")
        repo.notes.await { it.size == 1 }
        setDeletedAt(id, now.minus(Duration.ofDays(31)))

        repo.restore(listOf(id))
        runBlocking { repo.purgeTrash(now) }

        assertThat(
            repo.notes
                .await { true }
                .single()
                .deletedAt,
        ).isNull()
        val ops = outbox()
        assertThat(ops.filterIsInstance<SyncOp.NotePurge>()).isEmpty()
        assertThat((ops.last() as SyncOp.NotePatch).set["deletedAt"]).isEqualTo(JsonNull)
    }

    @Test
    fun seqAndDeviceIdSurviveReopeningTheDatabaseFile() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "reopen-test.db"
        context.deleteDatabase(name)
        val first = Room.databaseBuilder(context, FutabaDatabase::class.java, name).build()
        val firstRepo = RoomNoteRepository(first, uid, {}, scope)
        firstRepo.add("one")
        runBlocking { withTimeout(TIMEOUT_MS) { firstRepo.linkTarget(UID, "none") } }
        val seq = runBlocking { first.pendingOps(UID).single().seq }
        val device = runBlocking { first.deviceId(UID) }
        runBlocking { first.dao().deleteOutboxUpTo(UID, seq) }
        first.close()

        val second = Room.databaseBuilder(context, FutabaDatabase::class.java, name).build()
        try {
            val secondRepo = RoomNoteRepository(second, uid, {}, scope)
            secondRepo.add("two")
            runBlocking { withTimeout(TIMEOUT_MS) { secondRepo.linkTarget(UID, "none") } }
            assertThat(runBlocking { second.pendingOps(UID).single().seq }).isGreaterThan(seq)
            assertThat(runBlocking { second.deviceId(UID) }).isEqualTo(device)
        } finally {
            second.close()
            context.deleteDatabase(name)
        }
    }

    private fun newLabel(name: String) = runBlocking { withTimeout(TIMEOUT_MS) { repo.createLabel(name) } }

    private fun labelNames() = repo.labels.await { true }.map { it.name }

    @Test
    fun createLabelReusesACaseInsensitiveMatchOrRefusesItWhenAsked() {
        val id = newLabel("Work")

        assertThat(newLabel("WORK")).isEqualTo(id)
        assertThrows(DuplicateLabelNameException::class.java) {
            runBlocking { repo.createLabel("work", reuseExisting = false) }
        }
        assertThat(outbox().filterIsInstance<SyncOp.LabelPut>()).hasSize(1)
    }

    @Test
    fun renameRefusesAnotherLabelsNameButAllowsChangingOwnCase() {
        val work = newLabel("Work")
        val home = newLabel("Home")

        assertThrows(DuplicateLabelNameException::class.java) { runBlocking { repo.renameLabel(home, "WORK") } }
        runBlocking { repo.renameLabel(work, "WORK") }

        assertThat(labelNames()).containsExactly("WORK", "Home")
        val patch = outbox().last() as SyncOp.LabelPatch
        assertThat(patch.id).isEqualTo(work)
        assertThat(patch.set).isEqualTo(buildJsonObject { put("name", JsonPrimitive("WORK")) })
        assertThat(outbox().filterIsInstance<SyncOp.LabelPatch>()).hasSize(1)
    }

    @Test
    fun renameAndColourOfAMissingLabelFailWithoutWriting() {
        newLabel("Work")
        val sent = outbox().size

        assertThrows(IllegalStateException::class.java) { runBlocking { repo.renameLabel("bogus", "X") } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repo.setLabelColor("bogus", "red") } }

        assertThat(outbox()).hasSize(sent)
    }

    @Test
    fun colourIsSavedAndOnlyTheColourIsSent() {
        val id = newLabel("Work")

        runBlocking { repo.setLabelColor(id, "red") }

        assertThat(
            repo.labels
                .await { it.single().color == "red" }
                .single()
                .name,
        ).isEqualTo("Work")
        val patch = outbox().last() as SyncOp.LabelPatch
        assertThat(patch.set).isEqualTo(buildJsonObject { put("color", JsonPrimitive("red")) })
    }

    @Test
    fun reorderSendsOnlyMovedLabelsAndTheFlowFollowsTheOrder() {
        val a = newLabel("A")
        val b = newLabel("B")
        val c = newLabel("C")
        assertThat(labelNames()).containsExactly("A", "B", "C").inOrder()
        val sent = outbox().size

        repo.reorderLabels(listOf(a, c, b))

        assertThat(repo.labels.await { it.map { l -> l.name } == listOf("A", "C", "B") }.map { it.order })
            .containsExactly(0, 1, 2)
            .inOrder()
        val patches = outbox().drop(sent).filterIsInstance<SyncOp.LabelPatch>()
        assertThat(patches.map { it.id }).containsExactly(c, b).inOrder()
        assertThat(patches.map { it.set })
            .containsExactly(
                buildJsonObject { put("order", JsonPrimitive(1)) },
                buildJsonObject { put("order", JsonPrimitive(2)) },
            ).inOrder()
    }

    @Test
    fun labelsWithTheSameOrderAreListedInAStableOrder() {
        runBlocking {
            db.dao().upsertLabels(listOf(Label("b", "B", "", 0).toEntity(UID), Label("a", "A", "", 0).toEntity(UID)))
        }

        assertThat(repo.labels.await { it.size == 2 }.map { it.id }).containsExactly("a", "b").inOrder()
    }

    @Test
    fun newLabelsGetTheNextOrderWithoutWrappingPastTheLimit() {
        runBlocking { db.dao().upsertLabels(listOf(Label("top", "Top", "", Int.MAX_VALUE).toEntity(UID))) }

        newLabel("Next")

        val put = outbox().single() as SyncOp.LabelPut
        assertThat(put.order).isEqualTo(Int.MAX_VALUE)
    }

    @Test
    fun deleteLabelIsOneOpAndDetachesTrashedNotesToo() {
        val live = repo.add("a #foo")
        val trashed = repo.add("b #foo")
        repo.delete(listOf(trashed))
        val label = repo.labels.await { it.size == 1 }.single()
        repo.notes.await { n -> n.size == 2 && n.all { label.id in it.labelIds } }
        settle()
        val sent = outbox().size

        repo.deleteLabel(label.id)
        repo.deleteLabel("bogus")
        settle()

        assertThat(repo.notes.await { n -> n.all { it.labelIds.isEmpty() } }.map { it.id })
            .containsExactly(live, trashed)
        assertThat(outbox().drop(sent).map { it::class.simpleName }).containsExactly("LabelDelete")
        assertThat(storedLabelIds(live)).isEmpty()
        assertThat(storedLabelIds(trashed)).isEmpty()
    }

    private fun storedLabelIds(noteId: String) =
        runBlocking {
            db
                .dao()
                .notes(UID, listOf(noteId))
                .single()
                .toNote()
                .labelIds
        }

    @Test
    fun renameAndColourToTheCurrentValueWriteNothing() {
        val id = newLabel("Work")
        runBlocking { repo.setLabelColor(id, "red") }
        settle()
        val sent = outbox().size
        val callbacks = writes.get()

        runBlocking { repo.renameLabel(id, "Work") }
        runBlocking { repo.setLabelColor(id, "red") }
        settle()

        assertThat(outbox()).hasSize(sent)
        assertThat(writes.get()).isEqualTo(callbacks)
        runBlocking { repo.renameLabel(id, "WORK") }
        assertThat(outbox()).hasSize(sent + 1)
        assertThat(writes.get()).isEqualTo(callbacks + 1)
    }

    @Test
    fun deleteLabelForUndoThenRestoreBringsBackTheLabelAndItsNotes() {
        val live = repo.add("a #foo")
        val trashed = repo.add("b #foo")
        val other = repo.add("c")
        repo.delete(listOf(trashed))
        val label = repo.labels.await { it.size == 1 }.single()
        repo.notes.await { n -> n.size == 3 && n.count { label.id in it.labelIds } == 2 }

        val deleted = runBlocking { repo.deleteLabelForUndo(label.id) }
        assertThat(deleted.noteIds).containsExactly(live, trashed)
        assertThat(repo.labels.await { it.isEmpty() }).isEmpty()
        assertThat(storedLabelIds(live)).isEmpty()
        assertThat(storedLabelIds(trashed)).isEmpty()

        runBlocking { repo.restoreLabel(deleted) }

        assertThat(repo.labels.await { it.size == 1 }.single()).isEqualTo(label)
        val notes = repo.notes.await { n -> n.count { label.id in it.labelIds } == 2 }
        assertThat(notes.filter { label.id in it.labelIds }.map { it.id }).containsExactly(live, trashed)
        assertThat(notes.single { it.id == other }.labelIds).isEmpty()
        assertThat(storedLabelIds(live)).containsExactly(label.id)
        assertThat(storedLabelIds(trashed)).containsExactly(label.id)
    }

    @Test
    fun restoreReattachesOnlySurvivingNotes() {
        val now = Instant.now()
        val kept = repo.add("kept #foo")
        val purged = repo.add("gone #foo")
        val label = repo.labels.await { it.size == 1 }.single()
        repo.notes.await { n -> n.size == 2 && n.all { label.id in it.labelIds } }
        val deleted = runBlocking { repo.deleteLabelForUndo(label.id) }
        setDeletedAt(purged, now.minus(Duration.ofDays(31)))
        runBlocking { repo.purgeTrash(now) }
        val sent = outbox().size

        runBlocking { repo.restoreLabel(deleted) }

        assertThat(
            repo.notes
                .await { n -> n.single().labelIds == listOf(label.id) }
                .single()
                .id,
        ).isEqualTo(kept)
        val ops = outbox().drop(sent)
        assertThat(ops.map { it::class.simpleName }).containsExactly("LabelPut", "NotePatch").inOrder()
        val patch = ops[1] as SyncOp.NotePatch
        assertThat(patch.id).isEqualTo(kept)
        assertThat(patch.addLabels).containsExactly(label.id)
        assertThat(patch.removeLabels).isEmpty()
        assertThat(patch.set).isEmpty()
    }

    @Test
    fun labelWritesGoToOutboxInOrder() {
        val a = newLabel("A")
        val b = newLabel("B")
        runBlocking { repo.renameLabel(a, "A2") }
        runBlocking { repo.setLabelColor(b, "red") }
        repo.reorderLabels(listOf(b, a))
        repo.deleteLabel(a)
        settle()

        val ops = outbox()
        assertThat(ops.map { it::class.simpleName })
            .containsExactly(
                "LabelPut",
                "LabelPut",
                "LabelPatch",
                "LabelPatch",
                "LabelPatch",
                "LabelPatch",
                "LabelDelete",
            ).inOrder()
        assertThat(ops.map { it.id }).containsExactly(a, b, a, b, b, a, a).inOrder()
        assertThat(ops.map { it.seq }).isInStrictOrder()
        assertThat(ops.filterIsInstance<SyncOp.LabelDelete>()).hasSize(1)
    }

    @Test
    fun unknownLabelIdsOnNotesAreIgnored() {
        val id = repo.add("n #real")
        val real =
            repo.labels
                .await { it.size == 1 }
                .single()
                .id
        repo.setLabels(listOf(id), add = listOf("bogus"), remove = listOf("also-bogus"))
        settle()
        assertThat(outbox().filterIsInstance<SyncOp.NotePatch>()).isEmpty()
        val stored = runBlocking { db.dao().notes(UID, listOf(id)).single() }
        runBlocking { db.dao().upsertNotes(listOf(stored.copy(labelIds = "[\"ghost\",\"$real\"]"))) }

        assertThat(
            repo.notes
                .await { n -> n.isNotEmpty() }
                .single()
                .labelIds,
        ).containsExactly(real)
    }

    private fun setDeletedAt(
        id: String,
        at: Instant,
    ) = runBlocking {
        settle()
        val row = db.dao().notes(UID, listOf(id)).single()
        db.dao().upsertNotes(listOf(row.copy(deletedAt = at.toEpochMilli())))
    }
}
