package io.github.caffelatte23.futaba.core.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Every table is keyed by `uid`; nothing is deleted on sign-out (unsent changes must survive it).
 * [labelIds] is a JSON array of label ids, sorted.
 */
@Entity(tableName = "notes", primaryKeys = ["uid", "id"], indices = [Index("uid", "createdAt")])
data class NoteEntity(
    val uid: String,
    val id: String,
    val text: String,
    val pinned: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    val linkUrl: String?,
    val linkTitle: String?,
    val labelIds: String,
)

@Entity(tableName = "labels", primaryKeys = ["uid", "id"])
data class LabelEntity(
    val uid: String,
    val id: String,
    val name: String,
    val color: String,
    val sortOrder: Int,
)

/**
 * One unsent change. [seq] is `AUTOINCREMENT`, so a number is never reused even after the table is emptied.
 * [payload] is the op JSON without its `seq`; [noteId] is set for note ops (counted by `pendingWrites`).
 * [rejected] is set when the server refused the op: it stays here, is not sent again and is counted for the user.
 */
@Entity(tableName = "outbox", indices = [Index("uid")])
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val uid: String,
    val noteId: String?,
    val payload: String,
    @ColumnInfo(defaultValue = "0") val rejected: Boolean = false,
)

/** [deviceId] is generated on first use; the app data being cleared starts a new device. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val uid: String,
    val deviceId: String,
    val since: Long?,
    val epoch: String?,
)

@Suppress("TooManyFunctions") // one DAO for one database; splitting would only scatter the transaction's queries
@Dao
interface FutabaDao {
    @Query("SELECT * FROM notes WHERE uid = :uid ORDER BY createdAt DESC")
    fun observeNotes(uid: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM labels WHERE uid = :uid ORDER BY sortOrder, id")
    fun observeLabels(uid: String): Flow<List<LabelEntity>>

    @Query("SELECT COUNT(DISTINCT noteId) FROM outbox WHERE uid = :uid AND rejected = 0")
    fun observePendingNotes(uid: String): Flow<Int>

    @Query("SELECT * FROM notes WHERE uid = :uid")
    suspend fun notes(uid: String): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE uid = :uid AND id IN (:ids)")
    suspend fun notes(
        uid: String,
        ids: List<String>,
    ): List<NoteEntity>

    @Query("SELECT * FROM labels WHERE uid = :uid")
    suspend fun labels(uid: String): List<LabelEntity>

    @Query("SELECT id FROM notes WHERE uid = :uid")
    suspend fun noteIds(uid: String): List<String>

    @Query("SELECT id FROM labels WHERE uid = :uid")
    suspend fun labelIds(uid: String): List<String>

    @Query("UPDATE sync_state SET since = :since, epoch = :epoch WHERE uid = :uid")
    suspend fun setCursor(
        uid: String,
        since: Long?,
        epoch: String?,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotes(notes: List<NoteEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLabels(labels: List<LabelEntity>)

    @Query("DELETE FROM notes WHERE uid = :uid AND id IN (:ids)")
    suspend fun deleteNotes(
        uid: String,
        ids: List<String>,
    )

    @Query("DELETE FROM labels WHERE uid = :uid AND id IN (:ids)")
    suspend fun deleteLabels(
        uid: String,
        ids: List<String>,
    )

    @Insert
    suspend fun addToOutbox(entries: List<OutboxEntity>)

    @Query("SELECT * FROM outbox WHERE uid = :uid ORDER BY seq")
    suspend fun outbox(uid: String): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE uid = :uid AND rejected = 0 ORDER BY seq LIMIT :limit")
    suspend fun sendable(
        uid: String,
        limit: Int,
    ): List<OutboxEntity>

    @Query("UPDATE outbox SET rejected = 1 WHERE uid = :uid AND seq IN (:seqs)")
    suspend fun markRejected(
        uid: String,
        seqs: List<Long>,
    )

    @Query("SELECT COUNT(*) FROM outbox WHERE uid = :uid AND rejected = 1")
    suspend fun rejectedCount(uid: String): Int

    @Query("DELETE FROM outbox WHERE uid = :uid AND rejected = 0 AND seq <= :ackSeq")
    suspend fun deleteOutboxUpTo(
        uid: String,
        ackSeq: Long,
    )

    @Query("SELECT * FROM sync_state WHERE uid = :uid")
    suspend fun syncState(uid: String): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncState(state: SyncStateEntity)
}

val MIGRATION_1_2 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE outbox ADD COLUMN rejected INTEGER NOT NULL DEFAULT 0")
        }
    }

// No fallbackToDestructiveMigration: it would drop unsent changes. Write a migration for every schema change.
@Database(
    entities = [NoteEntity::class, LabelEntity::class, OutboxEntity::class, SyncStateEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class FutabaDatabase : RoomDatabase() {
    abstract fun dao(): FutabaDao
}
