package io.github.caffelatte23.futaba.core.data

import io.github.caffelatte23.futaba.core.data.sync.LocalSnapshot
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.data.sync.TEXT_LIMIT_BYTES
import io.github.caffelatte23.futaba.core.domain.LinkChange
import io.github.caffelatte23.futaba.core.domain.distinctLabelNames
import io.github.caffelatte23.futaba.core.domain.firstUrl
import io.github.caffelatte23.futaba.core.domain.linkChange
import io.github.caffelatte23.futaba.core.domain.parseHashtags
import io.github.caffelatte23.futaba.core.domain.resolveLabels
import io.github.caffelatte23.futaba.core.model.Label
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Placeholder: the real `seq` is assigned by the outbox when the op is stored. */
internal const val UNASSIGNED_SEQ = 0L

private const val MAX_NEW_LABELS_PER_WRITE = 100

/** The server rejects longer text, and a rejected create can never be repaired, so it is refused up front. */
internal fun requireWithinTextLimit(text: String) {
    if (text.toByteArray(Charsets.UTF_8).size > TEXT_LIMIT_BYTES) throw NoteTooLargeException()
}

/** The stored link of a live note whose first URL is still [url]; only the field that differs is sent. */
internal fun planLinkTitle(
    snapshot: LocalSnapshot,
    id: String,
    url: String,
    title: String,
): List<SyncOp> {
    val note = snapshot.notes[id]?.takeIf { it.deletedAt == null && firstUrl(it.text) == url }
    val changed = note != null && (note.linkUrl != url || note.linkTitle != title)
    return if (note == null || !changed) {
        emptyList()
    } else {
        listOf(
            notePatch(id) {
                if (note.linkUrl != url) put("linkUrl", JsonPrimitive(url))
                if (note.linkTitle != title) put("linkTitle", JsonPrimitive(title))
            },
        )
    }
}

internal fun notePatch(
    id: String,
    addLabels: List<String> = emptyList(),
    removeLabels: List<String> = emptyList(),
    set: JsonObjectBuilder.() -> Unit = {},
) = SyncOp.NotePatch(UNASSIGNED_SEQ, id, buildJsonObject(set), addLabels, removeLabels)

/** Next order after the last label (+ [offset]); stops at the 32-bit top the server accepts instead of wrapping. */
internal fun nextLabelOrder(
    top: Int?,
    offset: Int = 0,
): Int = ((top ?: -1).toLong() + 1 + offset).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/** New labels the text and [extraNames] need (as `label.put` ops) and the resulting label ids of the note. */
private fun planLabels(
    snapshot: LocalSnapshot,
    text: String,
    extraNames: List<String>,
    newId: () -> String,
): Pair<List<SyncOp.LabelPut>, List<String>> {
    val existing = snapshot.labels.values.toList()
    val resolved = resolveLabels(distinctLabelNames(parseHashtags(text) + extraNames), existing)
    val top = existing.maxOfOrNull(Label::order)
    val puts =
        resolved.newNames.take(MAX_NEW_LABELS_PER_WRITE).mapIndexed { i, name ->
            SyncOp.LabelPut(UNASSIGNED_SEQ, newId(), name, DEFAULT_LABEL_COLOR, nextLabelOrder(top, i))
        }
    return puts to (resolved.existingIds + puts.map { it.id })
}

@Suppress("LongParameterList") // plain inputs of one pure function; a holder class would only rename them
internal fun planAdd(
    snapshot: LocalSnapshot,
    id: String,
    text: String,
    extraLabelIds: List<String>,
    newLabelNames: List<String>,
    now: Long,
    newId: () -> String,
): List<SyncOp> {
    val (puts, ids) = planLabels(snapshot, text, newLabelNames, newId)
    val known = snapshot.labels.keys + puts.map { it.id }
    val labelIds = (ids + extraLabelIds.filter { it in known }).distinct()
    return puts + SyncOp.NoteCreate(UNASSIGNED_SEQ, id, text, false, now, now, null, labelIds, null, null)
}

/**
 * Labels become the text's `#` labels plus the note's manually attached ones. Only the label ids and fields that
 * change are sent; no change at all gives no ops.
 */
internal fun planUpdateText(
    snapshot: LocalSnapshot,
    id: String,
    text: String,
    now: Long,
    newId: () -> String,
): List<SyncOp> {
    val old = snapshot.notes[id] ?: return emptyList()
    val labels = snapshot.labels.values.toList()
    // Manual labels = existing ids on the note that its old text's `#` tags do not explain.
    val fromOldText = resolveLabels(parseHashtags(old.text), labels).existingIds.toSet()
    val manual = old.labelIds.filter { it in snapshot.labels && it !in fromOldText }
    val (puts, ids) = planLabels(snapshot, text, emptyList(), newId)
    val newIds = (ids + manual).distinct()
    val add = newIds - old.labelIds.toSet()
    val remove = old.labelIds - newIds.toSet()
    val change = linkChange(text, old.linkUrl, old.linkTitle)
    // A changed or removed URL drops the stored link; the title fetch writes the new one.
    val dropLink = change !is LinkChange.Keep
    val unchanged = text == old.text && add.isEmpty() && remove.isEmpty()
    return if (unchanged) {
        emptyList()
    } else {
        puts +
            notePatch(id, add, remove) {
                if (text != old.text) put("text", JsonPrimitive(text))
                put("updatedAt", JsonPrimitive(now))
                if (dropLink && old.linkUrl != null) put("linkUrl", JsonNull)
                if (dropLink && old.linkTitle != null) put("linkTitle", JsonNull)
            }
    }
}

/** A `label.patch` of [id] with only the name/color fields of [set] that differ from the stored label. */
internal fun planLabelPatch(
    snapshot: LocalSnapshot,
    id: String,
    set: JsonObject,
): List<SyncOp> {
    val label = checkNotNull(snapshot.labels[id]) { "label no longer exists" }
    val changed =
        JsonObject(
            set.filter { (key, value) ->
                value.jsonPrimitive.content !=
                    if (key == "name") label.name else label.color
            },
        )
    return if (changed.isEmpty()) emptyList() else listOf(SyncOp.LabelPatch(UNASSIGNED_SEQ, id, changed))
}
