package io.github.caffelatte23.futaba.entry.widget

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

class RecallWidgetSelectionTest {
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
