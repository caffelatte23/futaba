package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.Label
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test

private fun note(
    id: String,
    text: String,
    deletedAt: Long? = null,
) = SyncNote(id, text = text, createdAt = 1, updatedAt = 1, deletedAt = deletedAt)

private fun page(
    notes: List<SyncNote> = emptyList(),
    labels: List<SyncLabel> = emptyList(),
) = SyncResponse(false, 0, emptyList(), "e", 1, false, notes, labels)

private fun setText(
    seq: Long,
    id: String,
    text: String,
) = SyncOp.NotePatch(seq, id, buildJsonObject { put("text", JsonPrimitive(text)) }, emptyList(), emptyList())

class PullPageTest {
    @Test
    fun pendingOpsAreReappliedOnServerRow() {
        val merged = mergePage(emptyMap(), page(listOf(note("a", "server"))), listOf(setText(1, "a", "mine")))
        assertThat(merged.notes.getValue("a").text).isEqualTo("mine")
    }

    @Test
    fun withoutPendingOpsTheServerRowWins() {
        val merged = mergePage(emptyMap(), page(listOf(note("a", "server"))), emptyList())
        assertThat(merged.notes.getValue("a").text).isEqualTo("server")
    }

    @Test
    fun aPendingOpOnAnotherNoteDoesNotTouchThePage() {
        val merged = mergePage(emptyMap(), page(listOf(note("a", "server"))), listOf(setText(1, "b", "mine")))
        assertThat(merged.notes.keys).containsExactly("a")
        assertThat(merged.notes.getValue("a").text).isEqualTo("server")
    }

    @Test
    fun aPurgedNoteStaysGoneEvenWithAPendingRestore() {
        val restore =
            SyncOp.NotePatch(1, "a", buildJsonObject { put("deletedAt", JsonNull) }, emptyList(), emptyList())
        val merged = mergePage(emptyMap(), page(listOf(SyncNote("a", purged = true))), listOf(restore))
        assertThat(merged.notes).isEmpty()
    }

    @Test
    fun aPendingCreateCannotRecreateAPurgedNote() {
        val create = SyncOp.NoteCreate(1, "a", "x", false, 1, 1, null, emptyList(), null, null)
        val merged = mergePage(emptyMap(), page(listOf(SyncNote("a", purged = true))), listOf(create))
        assertThat(merged.notes).isEmpty()
    }

    @Test
    fun aDeletedLabelIsRemovedAndLeavesTheNotes() {
        val local = mapOf("l" to Label("l", "n", "c", 0))
        val n = SyncNote("a", text = "t", createdAt = 1, updatedAt = 1, labelIds = listOf("l"))
        val merged = mergePage(local, page(listOf(n), listOf(SyncLabel("l", deleted = true))), emptyList())
        assertThat(merged.labels).isEmpty()
    }

    @Test
    fun aPendingLabelPutRecreatesADeletedLabel() {
        val local = mapOf("l" to Label("l", "n", "c", 0))
        val put = SyncOp.LabelPut(1, "l", "n", "c", 0)
        val merged = mergePage(local, page(labels = listOf(SyncLabel("l", deleted = true))), listOf(put))
        assertThat(merged.labels.keys).containsExactly("l")
    }

    @Test
    fun sweepKeepsSeenAndPendingRows() {
        assertThat(sweepable(listOf("a", "b", "c", "d"), seen = setOf("a"), pendingIds = setOf("b")))
            .containsExactly("c", "d")
    }
}
