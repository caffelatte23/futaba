package io.github.caffelatte23.futaba.core.data.local

import androidx.room.withTransaction
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID

private val json = Json
private val idList = ListSerializer(String.serializer())

internal fun NoteEntity.toNote() =
    Note(
        id = id,
        text = text,
        labelIds = json.decodeFromString(idList, labelIds),
        pinned = pinned,
        createdAt = Instant.ofEpochMilli(createdAt),
        updatedAt = Instant.ofEpochMilli(updatedAt),
        deletedAt = deletedAt?.let(Instant::ofEpochMilli),
        linkUrl = linkUrl,
        linkTitle = linkTitle,
    )

internal fun Note.toEntity(uid: String) =
    NoteEntity(
        uid = uid,
        id = id,
        text = text,
        pinned = pinned,
        createdAt = createdAt.toEpochMilli(),
        updatedAt = updatedAt.toEpochMilli(),
        deletedAt = deletedAt?.toEpochMilli(),
        linkUrl = linkUrl,
        linkTitle = linkTitle,
        labelIds = json.encodeToString(idList, labelIds),
    )

internal fun LabelEntity.toLabel() = Label(id, name, color, sortOrder)

internal fun Label.toEntity(uid: String) = LabelEntity(uid, id, name, color, order)

/** The op is stored with a placeholder `seq`; the row's autoincremented `seq` is put back when it is read. */
internal fun SyncOp.toOutbox(uid: String) =
    OutboxEntity(
        uid = uid,
        noteId =
            when (this) {
                is SyncOp.NoteCreate, is SyncOp.NotePatch, is SyncOp.NotePurge -> id
                else -> null
            },
        payload = json.encodeToString(SyncOp.serializer(), this),
    )

internal fun OutboxEntity.toOp(): SyncOp =
    json.decodeFromJsonElement(
        SyncOp.serializer(),
        JsonObject(json.parseToJsonElement(payload).let { it as JsonObject } + ("seq" to JsonPrimitive(seq))),
    )

/** Unsent changes of [uid] in send order. */
suspend fun FutabaDatabase.pendingOps(uid: String): List<SyncOp> = dao().outbox(uid).map(OutboxEntity::toOp)

/** The id this install sends changes under; created on first use and gone with the app data. */
suspend fun FutabaDatabase.deviceId(uid: String): String =
    withTransaction {
        dao().syncState(uid)?.deviceId ?: UUID.randomUUID().toString().also {
            dao().insertSyncState(SyncStateEntity(uid, it, since = null, epoch = null))
        }
    }
