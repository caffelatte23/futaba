package io.github.caffelatte23.futaba.entry.widget

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.Note
import io.github.caffelatte23.futaba.testing.FakeNoteRepository
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class RecallWidgetSelectionTest {
    @Test
    fun widgetReadsNoteThroughRepository() =
        runTest {
            val repo = FakeNoteRepository { Instant.EPOCH }
            val id = repo.add("Recall")
            val now = Instant.parse("2026-01-01T00:00:00Z")
            assertThat(storedRecallPick(repo, id, now, ZoneOffset.UTC)).isEqualTo(repo.noteById(id))
            repo.delete(listOf(id))
            assertThat(storedRecallPick(repo, id, now, ZoneOffset.UTC)).isNull()
        }

    @Test
    fun timeoutKeepsStoredPick() =
        runTest {
            assertThat(
                recallSelections(
                    flow {
                        awaitCancellation()
                    },
                    storedPick = { note },
                    pick = List<Note>::firstOrNull,
                ).toList(),
            ).containsExactly(RecallSelection(note, loaded = false))
        }

    @Test
    fun timeoutWithoutStoredPickStaysUnknown() =
        runTest {
            assertThat(
                recallSelections(
                    flow {
                        awaitCancellation()
                    },
                    storedPick = { null },
                    pick = List<Note>::firstOrNull,
                ).toList(),
            ).containsExactly(RecallSelection(null, loaded = false))
        }

    @Test
    fun loadedWithoutCandidatesReplacesStoredPickWithEmpty() =
        runTest {
            assertThat(
                recallSelections(flowOf(emptyList()), storedPick = { note }, pick = List<Note>::firstOrNull).toList(),
            ).containsExactly(RecallSelection(note, loaded = false), RecallSelection(null, loaded = true))
                .inOrder()
        }

    private val note = Note("old", "Old note", emptyList(), false, Instant.EPOCH, Instant.EPOCH, null)
}
