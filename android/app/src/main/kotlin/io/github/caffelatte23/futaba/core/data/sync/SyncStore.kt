package io.github.caffelatte23.futaba.core.data.sync

import androidx.room.withTransaction
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.deviceId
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
}

private const val SQL_CHUNK = 500 // SQLite limits bound variables per statement
