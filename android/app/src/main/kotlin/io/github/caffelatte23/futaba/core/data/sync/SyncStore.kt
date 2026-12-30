package io.github.caffelatte23.futaba.core.data.sync

import androidx.room.withTransaction
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.deviceId
import io.github.caffelatte23.futaba.core.data.local.toEntity
import io.github.caffelatte23.futaba.core.data.local.toLabel
import io.github.caffelatte23.futaba.core.data.local.toOp

/** What the engine needs from the local database; every call is scoped to one [uid]. */
interface SyncStore {
    suspend fun deviceId(uid: String): String

    /** The oldest unsent ops in seq order, rejected ones excluded. */
    suspend fun pending(
        uid: String,
        limit: Int,
    ): List<SyncOp>

    /** One transaction: [rejected] ops are marked and kept, every other op up to [ackSeq] is removed. */
    suspend fun acknowledge(
        uid: String,
        ackSeq: Long,
        rejected: List<Long>,
    )

    suspend fun rejectedCount(uid: String): Int

    suspend fun cursor(uid: String): SyncCursor

    /**
     * One transaction: the page's rows replace the local ones with the unsent ops of [uid] applied on top, then the
     * cursor moves to the page's `rev`/`epoch` when [advance]. A non-null [sweep] (the last page of a full resync)
     * also removes the rows it does not contain that no unsent op touches. [restart] (the first pages of a full resync,
     * which do not advance) invalidates the stored cursor, so an interrupted resync starts over from zero.
     */
    suspend fun applyPage(
        uid: String,
        page: SyncResponse,
        advance: Boolean,
        sweep: SeenIds?,
        restart: Boolean = false,
    )
}

class RoomSyncStore(
    private val db: FutabaDatabase,
) : SyncStore {
    override suspend fun deviceId(uid: String) = db.deviceId(uid)

    override suspend fun pending(
        uid: String,
        limit: Int,
    ) = db.dao().sendable(uid, limit).map { it.toOp() }

    override suspend fun acknowledge(
        uid: String,
        ackSeq: Long,
        rejected: List<Long>,
    ) = db.withTransaction {
        rejected.chunked(SQL_CHUNK).forEach { db.dao().markRejected(uid, it) }
        db.dao().deleteOutboxUpTo(uid, ackSeq)
    }

    override suspend fun rejectedCount(uid: String) = db.dao().rejectedCount(uid)

    override suspend fun cursor(uid: String) =
        db.dao().syncState(uid)?.let { SyncCursor(it.since, it.epoch) } ?: SyncCursor(null, null)

    override suspend fun applyPage(
        uid: String,
        page: SyncResponse,
        advance: Boolean,
        sweep: SeenIds?,
        restart: Boolean,
    ) = db.withTransaction {
        val dao = db.dao()
        // Read inside the transaction: a user write is either before it (its op is pending here) or after it.
        val pending = dao.sendable(uid, Int.MAX_VALUE).map { it.toOp() }
        val merged = mergePage(dao.labels(uid).map { it.toLabel() }.associateBy { it.id }, page, pending)
        val noteIds = page.notes.map { it.id }
        dao.upsertNotes(noteIds.mapNotNull { merged.notes[it] }.map { it.toEntity(uid) })
        noteIds.filter { it !in merged.notes }.chunked(SQL_CHUNK).forEach { dao.deleteNotes(uid, it) }
        val labelIds = page.labels.map { it.id }
        dao.upsertLabels(labelIds.mapNotNull { merged.labels[it] }.map { it.toEntity(uid) })
        labelIds.filter { it !in merged.labels }.chunked(SQL_CHUNK).forEach { dao.deleteLabels(uid, it) }
        if (sweep != null) {
            val touchedNotes = pending.filter { it.isNoteOp() }.map { it.id }.toSet()
            val touchedLabels = pending.filterNot { it.isNoteOp() }.map { it.id }.toSet()
            sweepable(dao.noteIds(uid), sweep.notes, touchedNotes)
                .chunked(SQL_CHUNK)
                .forEach { dao.deleteNotes(uid, it) }
            sweepable(dao.labelIds(uid), sweep.labels, touchedLabels)
                .chunked(SQL_CHUNK)
                .forEach { dao.deleteLabels(uid, it) }
        }
        if (advance) {
            dao.setCursor(uid, page.rev, page.epoch)
        } else if (restart) {
            dao.setCursor(uid, null, null)
        }
    }

    private fun SyncOp.isNoteOp() = this is SyncOp.NoteCreate || this is SyncOp.NotePatch || this is SyncOp.NotePurge
}

private const val SQL_CHUNK = 500 // SQLite limits bound variables per statement
