@file:Suppress("TooManyFunctions") // implements the NoteRepository contract plus small private helpers

package io.github.caffelatte23.futaba.core.data

import android.util.Log
import androidx.room.withTransaction
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.toEntity
import io.github.caffelatte23.futaba.core.data.local.toLabel
import io.github.caffelatte23.futaba.core.data.local.toNote
import io.github.caffelatte23.futaba.core.data.local.toOutbox
import io.github.caffelatte23.futaba.core.data.sync.LocalSnapshot
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.data.sync.applyOp
import io.github.caffelatte23.futaba.core.domain.LinkChange
import io.github.caffelatte23.futaba.core.domain.firstUrl
import io.github.caffelatte23.futaba.core.domain.linkChange
import io.github.caffelatte23.futaba.core.link.LinkTitleScheduler
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val TAG = "RoomNoteRepository"
private const val ID_CHUNK = 500 // SQLite limits bound variables per statement
private const val TRASH_DAYS = 30L
private val TRASH_RETENTION: Duration = Duration.ofDays(TRASH_DAYS)

/**
 * [NoteRepository] over Room. Not bound in DI yet (B3 wires it together with the sync engine).
 *
 * Every user operation is one Room transaction that updates the rows and appends the ops to the outbox, so a
 * change and its pending op never exist without each other. The rows are updated through `applyOp`, the same
 * rules the server applies, so the local view equals what the server will compute. Writes never wait for the
 * network or the login: a null uid drops the write (callers disable writing without a uid).
 *
 * Operations run one at a time in call order on [scope], under the uid current at call time; [onLocalWrite] is
 * called after each transaction that changed something. Reads are scoped to the current uid and a uid change
 * switches them; nothing is deleted on sign-out.
 */
@Suppress("InjectDispatcher") // one fixed Default dispatcher for the repository's own scope and mapping
@OptIn(ExperimentalCoroutinesApi::class)
class RoomNoteRepository
    constructor(
        private val db: FutabaDatabase,
        private val uid: StateFlow<String?>,
        private val onLocalWrite: () -> Unit,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        private val linkTitles: LinkTitleScheduler = LinkTitleScheduler { _, _, _ -> },
    ) : NoteRepository {
        private class Request(
            val run: suspend () -> Unit,
            val fail: (Throwable) -> Unit,
        )

        private val closed = IllegalStateException("repository closed")

        // A request that is dropped (consumer cancelled while receiving, queue cancelled) still completes.
        private val queue = Channel<Request>(Channel.UNLIMITED) { it.fail(closed) }

        // Internal so tests can wait for the consumer to finish after the scope is cancelled.
        internal val consumer: Job

        init {
            consumer = scope.launch { for (job in queue) job.run() }
            // Runs even when the scope was already cancelled and the body never started: refuse new work and
            // fail what was never run, so nobody waits forever.
            consumer.invokeOnCompletion {
                queue.close()
                generateSequence { queue.tryReceive().getOrNull() }.forEach { it.fail(closed) }
            }
        }

        // Mapping rows never runs on the collector's (UI) thread.
        private val decodeContext = Dispatchers.Default

        override val notes: Flow<List<Note>> =
            uid
                .flatMapLatest { u ->
                    if (u == null) {
                        flowOf(emptyList())
                    } else {
                        combine(db.dao().observeNotes(u), db.dao().observeLabels(u)) { rows, labelRows ->
                            val known = labelRows.map { it.id }.toSet()
                            rows.map { row ->
                                row.toNote().let { it.copy(labelIds = it.labelIds.filter(known::contains)) }
                            }
                        }
                    }
                }.flowOn(decodeContext)

        override val labels: Flow<List<Label>> =
            uid
                .flatMapLatest { u ->
                    if (u ==
                        null
                    ) {
                        flowOf(emptyList())
                    } else {
                        db.dao().observeLabels(u).map { it.map { l -> l.toLabel() } }
                    }
                }.flowOn(decodeContext)

        override val pendingWrites: Flow<Int> =
            uid.flatMapLatest { u -> if (u == null) flowOf(0) else db.dao().observePendingNotes(u) }

        /** Runs [block] in call order; the deferred fails with the block's exception (logged), never with a crash. */
        @Suppress("TooGenericExceptionCaught")
        private fun <T> enqueue(
            op: String,
            uid: String? = this.uid.value,
            block: suspend (String) -> T,
        ): CompletableDeferred<T> {
            val result = CompletableDeferred<T>()
            if (uid == null) {
                Log.w(TAG, "$op dropped: not signed in")
                result.completeExceptionally(IllegalStateException("$op failed: not signed in"))
                return result
            }
            val run: suspend () -> Unit = {
                try {
                    result.complete(block(uid))
                } catch (e: CancellationException) {
                    // Only the owning scope ending stops the queue; a cancelled single job fails alone.
                    result.completeExceptionally(IllegalStateException("$op cancelled", e))
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    Log.w(TAG, "$op failed", e)
                    result.completeExceptionally(e)
                }
            }
            check(
                consumer.isActive && queue.trySend(Request(run) { result.completeExceptionally(it) }).isSuccess,
            ) { "$op failed: repository closed" }
            return result
        }

        /**
         * One transaction: [plan] sees the rows of [noteIds] (all notes when null) and the labels, the ops it returns
         * are applied to them with `applyOp`, the changed rows are written and the ops are appended to the outbox.
         */
        private suspend fun commit(
            uid: String,
            noteIds: List<String>? = emptyList(),
            plan: (LocalSnapshot) -> List<SyncOp>,
        ) {
            val ops =
                db.withTransaction {
                    val dao = db.dao()
                    val rows =
                        if (noteIds ==
                            null
                        ) {
                            dao.notes(uid)
                        } else {
                            noteIds.distinct().chunked(ID_CHUNK).flatMap { dao.notes(uid, it) }
                        }
                    val before =
                        LocalSnapshot(
                            rows
                                .map {
                                    it.toNote()
                                }.associateBy { it.id },
                            dao.labels(uid).map { it.toLabel() }.associateBy { it.id },
                        )
                    val ops = plan(before)
                    val after = ops.fold(before, ::applyOp)
                    dao.upsertNotes(
                        after.notes.values
                            .filter { before.notes[it.id] != it }
                            .map { it.toEntity(uid) },
                    )
                    (before.notes.keys - after.notes.keys).chunked(ID_CHUNK).forEach { dao.deleteNotes(uid, it) }
                    dao.upsertLabels(
                        after.labels.values
                            .filter { before.labels[it.id] != it }
                            .map { it.toEntity(uid) },
                    )
                    (before.labels.keys - after.labels.keys).chunked(ID_CHUNK).forEach { dao.deleteLabels(uid, it) }
                    dao.addToOutbox(ops.map { it.toOutbox(uid) })
                    ops
                }
            if (ops.isNotEmpty()) onLocalWrite()
        }

        private fun now() = System.currentTimeMillis()

        private fun newId() = UUID.randomUUID().toString()

        override fun add(
            text: String,
            extraLabelIds: List<String>,
            newLabelNames: List<String>,
        ): String {
            requireWithinTextLimit(text)
            val id = newId()
            enqueue("add") { u ->
                commit(u) { planAdd(it, id, text, extraLabelIds, newLabelNames, now(), ::newId) }
                firstUrl(text)?.let { linkTitles.schedule(u, id, it) }
            }
            return id
        }

        override fun updateText(
            id: String,
            text: String,
        ) {
            requireWithinTextLimit(text)
            enqueue("updateText") { u ->
                var fetch: String? = null
                commit(u, listOf(id)) { snapshot ->
                    val ops = planUpdateText(snapshot, id, text, now(), ::newId)
                    val old = snapshot.notes[id]
                    if (ops.isNotEmpty() && old != null) {
                        fetch = (linkChange(text, old.linkUrl, old.linkTitle) as? LinkChange.Fetch)?.url
                    }
                    ops
                }
                fetch?.let { linkTitles.schedule(u, id, it) }
            }
        }

        // Only while the stored note is live and its first URL is still [url]; a failure writes nothing.
        override suspend fun setLinkTitle(
            uid: String,
            id: String,
            url: String,
            title: String,
        ) {
            if (this.uid.value != uid) return
            runCatching {
                enqueue("setLinkTitle", uid) { u ->
                    commit(u, listOf(id)) { planLinkTitle(it, id, url, title) }
                }.await()
            }.onFailure { if (it is CancellationException) throw it }
        }

        override suspend fun linkTarget(
            uid: String,
            id: String,
        ): String? {
            if (this.uid.value != uid) return null
            return runCatching {
                // Queued behind earlier writes so the read sees them.
                enqueue("linkTarget", uid) { u -> db.dao().notes(u, listOf(id)).firstOrNull() }.await()
            }.onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.takeIf { it.deletedAt == null && this.uid.value == uid }
                ?.let { firstUrl(it.text) }
        }

        override fun setLabels(
            ids: List<String>,
            add: List<String>,
            remove: List<String>,
        ) {
            enqueue("setLabels") { u ->
                commit(u, ids) { s ->
                    ids.distinct().mapNotNull { s.notes[it] }.mapNotNull { n ->
                        val added = add.filter { it in s.labels && it !in n.labelIds && it !in remove }.distinct()
                        val removed = remove.filter { it in n.labelIds }.distinct()
                        if (added.isEmpty() && removed.isEmpty()) {
                            null
                        } else {
                            notePatch(n.id, added, removed) { put("updatedAt", JsonPrimitive(now())) }
                        }
                    }
                }
            }
        }

        override fun setPinned(
            id: String,
            pinned: Boolean,
        ) = patchNotes("setPinned", listOf(id), { it.pinned != pinned }) {
            put("pinned", JsonPrimitive(pinned))
            put("updatedAt", JsonPrimitive(now()))
        }

        override fun delete(ids: List<String>) =
            patchNotes("delete", ids, { it.deletedAt == null }) { put("deletedAt", JsonPrimitive(now())) }

        override fun restore(ids: List<String>) =
            patchNotes("restore", ids, { it.deletedAt != null }) { put("deletedAt", JsonNull) }

        private fun patchNotes(
            op: String,
            ids: List<String>,
            applies: (Note) -> Boolean,
            set: JsonObjectBuilder.() -> Unit,
        ) {
            enqueue(op) { u ->
                commit(
                    u,
                    ids,
                ) { s ->
                    ids
                        .distinct()
                        .mapNotNull { s.notes[it] }
                        .filter(applies)
                        .map { notePatch(it.id, set = set) }
                }
            }
        }

        override suspend fun note(id: String): Note? {
            val current = uid.value ?: return null
            return db
                .dao()
                .notes(current, listOf(id))
                .firstOrNull()
                ?.takeIf { uid.value == current }
                ?.toNote()
        }

        override suspend fun purge(notes: List<Note>) {
            enqueue("purge") { u ->
                commit(u, notes.map(Note::id)) { snapshot ->
                    requireCurrent(u)
                    notes.mapNotNull { note ->
                        note.deletedAt
                            ?.takeIf { it == snapshot.notes[note.id]?.deletedAt }
                            ?.let { SyncOp.NotePurge(UNASSIGNED_SEQ, note.id, it.toEpochMilli()) }
                    }
                }
            }.await()
        }

        override suspend fun purgeTrash(now: Instant) {
            val limit = now.minus(TRASH_RETENTION).toEpochMilli()
            val current = uid.value ?: return
            enqueue("purgeTrash", current) { u ->
                commit(u, null) { s ->
                    s.notes.values.mapNotNull { n ->
                        n.deletedAt?.toEpochMilli()?.takeIf { it < limit }?.let {
                            SyncOp.NotePurge(
                                UNASSIGNED_SEQ,
                                n.id,
                                it,
                            )
                        }
                    }
                }
            }.await()
        }

        override suspend fun createLabel(
            name: String,
            reuseExisting: Boolean,
        ): String =
            enqueue("createLabel") { u ->
                requireCurrent(u)
                var id = ""
                commit(u) { s ->
                    val existing = s.labels.values.firstOrNull { it.name.equals(name, ignoreCase = true) }
                    if (existing != null) {
                        if (!reuseExisting) throw DuplicateLabelNameException()
                        id = existing.id
                        emptyList()
                    } else {
                        id = newId()
                        listOf(
                            putLabel(
                                id,
                                name,
                                DEFAULT_LABEL_COLOR,
                                nextLabelOrder(s.labels.values.maxOfOrNull(Label::order)),
                            ),
                        )
                    }
                }
                id
            }.await()

        override suspend fun renameLabel(
            id: String,
            name: String,
        ) = patchLabel("renameLabel", id) { s ->
            if (s.labels.values.any {
                    it.id != id &&
                        it.name.equals(
                            name,
                            ignoreCase = true,
                        )
                }
            ) {
                throw DuplicateLabelNameException()
            }
            buildJsonObject { put("name", JsonPrimitive(name)) }
        }

        override suspend fun setLabelColor(
            id: String,
            color: String,
        ) = patchLabel("setLabelColor", id) { buildJsonObject { put("color", JsonPrimitive(color)) } }

        private suspend fun patchLabel(
            op: String,
            id: String,
            set: (LocalSnapshot) -> JsonObject,
        ) {
            enqueue(op) { u ->
                commit(u) { s ->
                    check(id in s.labels) { "label no longer exists" }
                    planLabelPatch(s, id, set(s))
                }
            }.await()
        }

        override fun reorderLabels(idsInOrder: List<String>) {
            enqueue("reorderLabels") { u ->
                commit(u) { s ->
                    idsInOrder.mapIndexedNotNull { i, id ->
                        s.labels[id]?.takeIf { it.order != i }?.let {
                            SyncOp.LabelPatch(UNASSIGNED_SEQ, id, buildJsonObject { put("order", JsonPrimitive(i)) })
                        }
                    }
                }
            }
        }

        override fun deleteLabel(id: String) {
            enqueue("deleteLabel") { u ->
                commit(u, null) { s ->
                    listOfNotNull(
                        SyncOp.LabelDelete(UNASSIGNED_SEQ, id).takeIf {
                            id in
                                s.labels
                        },
                    )
                }
            }
        }

        override suspend fun deleteLabelForUndo(id: String): DeletedLabel =
            enqueue("deleteLabelForUndo") { u ->
                requireCurrent(u)
                var deleted: DeletedLabel? = null
                commit(u, null) { s ->
                    val label = checkNotNull(s.labels[id]) { "label no longer exists" }
                    deleted =
                        DeletedLabel(
                            label,
                            s.notes.values
                                .filter { id in it.labelIds }
                                .map { it.id },
                            u,
                        )
                    listOf(SyncOp.LabelDelete(UNASSIGNED_SEQ, id))
                }
                checkNotNull(deleted)
            }.await()

        override suspend fun restoreLabel(deleted: DeletedLabel) {
            val label = deleted.label
            enqueue("restoreLabel", deleted.uid ?: uid.value) { u ->
                requireCurrent(u)
                commit(u, deleted.noteIds) { s ->
                    listOf(putLabel(label.id, label.name, label.color, label.order)) +
                        deleted.noteIds.distinct().filter { it in s.notes }.map {
                            notePatch(
                                it,
                                addLabels = listOf(label.id),
                            )
                        }
                }
            }.await()
        }

        // An undo or a create captured under one account must not touch another one, or a signed-out state.
        private fun requireCurrent(captured: String) = check(uid.value == captured) { "uid changed" }

        private fun putLabel(
            id: String,
            name: String,
            color: String,
            order: Int,
        ) = SyncOp.LabelPut(UNASSIGNED_SEQ, id, name, color, order)
    }
