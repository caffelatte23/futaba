package io.github.caffelatte23.futaba.core.data.sync

import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import java.time.Instant

/** Where the next pull starts; `null` since means this account never pulled. */
data class SyncCursor(
    val since: Long?,
    val epoch: String?,
)

/** The ids the server sent during one full resync, live or tombstoned. Only the last page may sweep with them. */
class SeenIds {
    val notes = mutableSetOf<String>()
    val labels = mutableSetOf<String>()

    fun clear() {
        notes.clear()
        labels.clear()
    }

    fun add(page: SyncResponse) {
        page.notes.mapTo(notes) { it.id }
        page.labels.mapTo(labels) { it.id }
    }
}

/**
 * One page laid over the local labels: the page's notes and labels are the server's, then [pending] (this account's
 * unsent, unrejected ops in seq order) is applied on top, so a change made after the server computed the page is not
 * undone. Only the page's own notes are in the result; notes outside the page keep their local row.
 *
 * Tombstones (`purged`, `deleted`) mean the row is gone and stay gone: the server ignores later ops on a purged note,
 * so a pending restore of it must not bring the row back here, and `applyOp` already treats it that way. A pending
 * `label.put` of a deleted label does recreate it, as the server does.
 */
fun mergePage(
    localLabels: Map<String, Label>,
    page: SyncResponse,
    pending: List<SyncOp>,
): LocalSnapshot {
    val deletedLabels =
        page.labels
            .filter { it.deleted }
            .map { it.id }
            .toSet()
    val labels =
        localLabels - deletedLabels +
            page.labels.filterNot { it.deleted }.associate { it.id to Label(it.id, it.name, it.color, it.order) }
    val notes =
        page.notes.filterNot { it.purged }.associate {
            it.id to
                Note(
                    id = it.id,
                    text = it.text,
                    labelIds = it.labelIds,
                    pinned = it.pinned,
                    createdAt = Instant.ofEpochMilli(it.createdAt),
                    updatedAt = Instant.ofEpochMilli(it.updatedAt),
                    deletedAt = it.deletedAt?.let(Instant::ofEpochMilli),
                    linkUrl = it.linkUrl,
                    linkTitle = it.linkTitle,
                )
        }
    val base =
        LocalSnapshot(
            notes,
            labels,
            purgedNoteIds =
                page.notes
                    .filter { it.purged }
                    .map { it.id }
                    .toSet(),
            deletedLabelIds = deletedLabels,
        )
    return pending.fold(base, ::applyOp)
}

/** Ids of [local] rows a full resync may remove: not sent by the server and not touched by an unsent op. */
fun sweepable(
    local: Collection<String>,
    seen: Set<String>,
    pendingIds: Set<String>,
): List<String> = local.filter { it !in seen && it !in pendingIds }
