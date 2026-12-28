package io.github.caffelatte23.futaba.feature.trash

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.core.model.Note
import io.github.caffelatte23.futaba.testing.FakeNoteRepository
import io.github.caffelatte23.futaba.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

class TrashViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test
    fun trashUsesRepositoryPurge() =
        runTest {
            val repo = FakeNoteRepository()
            val id = repo.add("Delete")
            repo.delete(listOf(id))
            val targets = repo.notes.first()
            TrashViewModel(repo, main.dispatcher).deleteForever(targets)
            main.dispatcher.scheduler.advanceUntilIdle()
            assertThat(repo.purgeCalls).containsExactly(targets)
            assertThat(repo.notes.first()).isEmpty()
        }

    @Test
    fun trashRestoreRemovesFromTrash() =
        runTest {
            val repo = FakeNoteRepository()
            val active = repo.add("Active")
            val deleted = repo.add("Deleted")
            repo.delete(listOf(deleted))
            val vm = TrashViewModel(repo, main.dispatcher)

            vm.notes.test {
                val initial = awaitItem()
                val inTrash = if (initial.isEmpty()) awaitItem() else initial
                assertThat(inTrash.map { it.id }).containsExactly(deleted)
                vm.restore(inTrash.single())
                assertThat(awaitItem()).isEmpty()
            }
            assertThat(
                repo.notes
                    .first()
                    .filter { it.deletedAt == null }
                    .map { it.id },
            ).containsExactly(active, deleted)
        }

    @Test
    fun permanentDeleteSkipsRequestedRestoresAndIgnoresRepeatedClicks() =
        runTest {
            val repo = FakeNoteRepository()
            val restored = repo.add("Restore")
            val deleted = repo.add("Delete")
            val active = repo.add("Active")
            repo.delete(listOf(restored, deleted))
            val pending = CompletableDeferred<Unit>()
            val calls = mutableListOf<List<Note>>()
            val blockingRepo =
                object : NoteRepository by repo {
                    override suspend fun purge(notes: List<Note>) {
                        calls.add(notes)
                        pending.await()
                    }
                }
            val vm = TrashViewModel(blockingRepo, main.dispatcher)

            vm.notes.test {
                val initial = awaitItem()
                val inTrash = if (initial.isEmpty()) awaitItem() else initial
                val expected = inTrash.first { it.id == deleted }
                vm.restore(inTrash.first { it.id == restored })
                vm.deleteForever(inTrash + repo.notes.first().first { it.id == active })
                vm.deleteForever(listOf(expected))

                assertThat(awaitItem().map { it.id }).containsExactly(deleted)
                assertThat(calls).containsExactly(listOf(expected))
                pending.complete(Unit)
            }
        }
}
