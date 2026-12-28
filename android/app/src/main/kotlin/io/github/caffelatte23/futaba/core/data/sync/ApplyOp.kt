package io.github.caffelatte23.futaba.core.data.sync

import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant

/** Same semantics as the server's one-by-one replay (server/test/ops.test.ts). */
fun applyOp(
    snapshot: LocalSnapshot,
    op: SyncOp,
): LocalSnapshot =
    when (op) {
        is SyncOp.NoteCreate -> {
            create(snapshot, op)
        }

        is SyncOp.NotePatch -> {
            patch(snapshot, op)
        }

        is SyncOp.NotePurge -> {
            purge(snapshot, op)
        }

        is SyncOp.LabelPut -> {
            snapshot.copy(
                labels = snapshot.labels + (op.id to Label(op.id, op.name, op.color, op.order)),
                deletedLabelIds = snapshot.deletedLabelIds - op.id,
            )
        }

        is SyncOp.LabelPatch -> {
            snapshot.labels[op.id]?.let { label ->
                val patched =
                    label.copy(
                        name = op.set.read("name", label.name) { it.jsonPrimitive.content },
                        color = op.set.read("color", label.color) { it.jsonPrimitive.content },
                        order = op.set.read("order", label.order) { it.jsonPrimitive.int },
                    )
                snapshot.copy(labels = snapshot.labels + (op.id to patched))
            } ?: snapshot
        }

        is SyncOp.LabelDelete -> {
            snapshot.copy(
                notes =
                    snapshot.notes.mapValues { (_, note) ->
                        note.copy(
                            labelIds =
                                note.labelIds.filterNot {
                                    it ==
                                        op.id
                                },
                        )
                    },
                labels = snapshot.labels - op.id,
                deletedLabelIds = snapshot.deletedLabelIds + op.id,
            )
        }
    }

private fun create(
    snapshot: LocalSnapshot,
    op: SyncOp.NoteCreate,
): LocalSnapshot {
    if (op.id in snapshot.notes || op.id in snapshot.purgedNoteIds) return snapshot
    val note =
        Note(
            id = op.id,
            text = op.text,
            labelIds = op.labelIds.filter { it in snapshot.labels },
            pinned = op.pinned,
            createdAt = Instant.ofEpochMilli(op.createdAt),
            updatedAt = Instant.ofEpochMilli(op.updatedAt),
            deletedAt = op.deletedAt?.let(Instant::ofEpochMilli),
            linkUrl = op.linkUrl,
            linkTitle = op.linkTitle,
        )
    return snapshot.copy(notes = snapshot.notes + (op.id to note))
}

private fun patch(
    snapshot: LocalSnapshot,
    op: SyncOp.NotePatch,
): LocalSnapshot {
    val note = snapshot.notes[op.id] ?: return snapshot
    val set = op.set
    // Adds only reach live labels; removes win; the result is sorted like the server's.
    val ids = (note.labelIds + op.addLabels.filter { it in snapshot.labels }).toSortedSet()
    ids.removeAll(op.removeLabels.toSet())
    val patched =
        note.copy(
            text = set.read("text", note.text) { it.jsonPrimitive.content },
            pinned = set.read("pinned", note.pinned) { it.jsonPrimitive.boolean },
            updatedAt = set.read("updatedAt", note.updatedAt) { Instant.ofEpochMilli(it.jsonPrimitive.long) },
            deletedAt = set.readNullable("deletedAt", note.deletedAt) { Instant.ofEpochMilli(it.jsonPrimitive.long) },
            linkUrl = set.readNullable("linkUrl", note.linkUrl) { it.jsonPrimitive.content },
            linkTitle = set.readNullable("linkTitle", note.linkTitle) { it.jsonPrimitive.content },
            labelIds = ids.toList(),
        )
    return snapshot.copy(notes = snapshot.notes + (op.id to patched))
}

private fun purge(
    snapshot: LocalSnapshot,
    op: SyncOp.NotePurge,
): LocalSnapshot {
    val note = snapshot.notes[op.id]
    if (note?.deletedAt?.toEpochMilli() != op.deletedAt) return snapshot
    return snapshot.copy(notes = snapshot.notes - op.id, purgedNoteIds = snapshot.purgedNoteIds + op.id)
}

private fun <T : Any> JsonObject.read(
    key: String,
    current: T,
    parse: (JsonElement) -> T,
): T = this[key]?.let(parse) ?: current

/** Absent keeps [current]; an explicit JSON null clears to null. */
private fun <T : Any> JsonObject.readNullable(
    key: String,
    current: T?,
    parse: (JsonElement) -> T,
): T? = if (key !in this) current else this[key]?.takeUnless { it is JsonNull }?.let(parse)
