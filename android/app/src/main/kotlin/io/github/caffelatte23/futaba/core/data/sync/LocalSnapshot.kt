package io.github.caffelatte23.futaba.core.data.sync

import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note

/**
 * Tombstones are bare id sets: a purged note or deleted label only needs to block
 * re-creation and make later ops on it no-ops, so no row data is kept.
 */
data class LocalSnapshot(
    val notes: Map<String, Note>,
    val labels: Map<String, Label>,
    val purgedNoteIds: Set<String> = emptySet(),
    val deletedLabelIds: Set<String> = emptySet(),
)
