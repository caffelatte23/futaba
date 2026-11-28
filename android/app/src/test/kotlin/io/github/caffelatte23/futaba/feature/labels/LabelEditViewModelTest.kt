package io.github.caffelatte23.futaba.feature.labels

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.testing.FakeNoteRepository
import io.github.caffelatte23.futaba.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LabelEditViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repo = FakeNoteRepository()

    @Test
    fun editSheetRejectsBlankAndDuplicate() =
        runTest {
            repo.createLabel("Work")
            val other = repo.createLabel("Other")
            val note = repo.add("Original #Other")
            val vm = LabelEditViewModel(repo, main.dispatcher)
            vm.openEdit(repo.labels.first().single { it.id == other })

            vm.changeSheetName("  ")
            vm.saveSheet()
            runCurrent()
            assertThat(vm.sheet.value?.error).isEqualTo(LabelEditError.Blank)

            vm.changeSheetName(" wORK ")
            vm.saveSheet()
            runCurrent()
            assertThat(vm.sheet.value?.error).isEqualTo(LabelEditError.Duplicate)
            assertThat(repo.labels.first().map { it.name }).containsExactly("Work", "Other")

            vm.changeSheetName(" OTHER ")
            vm.saveSheet()
            runCurrent()
            assertThat(vm.sheet.value).isNull()
            assertThat(repo.labels.first().map { it.name }).containsExactly("Work", "OTHER")
            assertThat(
                repo.notes
                    .first()
                    .single { it.id == note }
                    .text,
            ).isEqualTo("Original #Other")
        }

    @Test
    fun saveRenamesAndRecolorsInOneAction() =
        runTest {
            val id = repo.createLabel("Work")
            val renames = mutableListOf<Pair<String, String>>()
            val colors = mutableListOf<Pair<String, String>>()
            val recording =
                object : NoteRepository by repo {
                    override suspend fun renameLabel(
                        id: String,
                        name: String,
                    ) {
                        renames += id to name
                        repo.renameLabel(id, name)
                    }

                    override suspend fun setLabelColor(
                        id: String,
                        color: String,
                    ) {
                        colors += id to color
                        repo.setLabelColor(id, color)
                    }
                }
            val vm = LabelEditViewModel(recording, main.dispatcher)
            vm.openEdit(repo.labels.first().single { it.id == id })

            vm.changeSheetName(" Home ")
            vm.changeSheetColor("#5B92D6")
            vm.saveSheet()
            runCurrent()

            assertThat(renames).containsExactly(id to "Home")
            assertThat(colors).containsExactly(id to "#5B92D6")
            assertThat(vm.sheet.value).isNull()
            val saved = repo.labels.first().single()
            assertThat(saved.name).isEqualTo("Home")
            assertThat(saved.color).isEqualTo("#5B92D6")
        }

    @Test
    fun newLabelSheetCreatesWithColor() =
        runTest {
            repo.createLabel("Work")
            val vm = LabelEditViewModel(repo, main.dispatcher)
            vm.openNew()
            assertThat(vm.sheet.value?.id).isNull()

            vm.changeSheetName("work")
            vm.saveSheet()
            runCurrent()
            assertThat(vm.sheet.value?.error).isEqualTo(LabelEditError.Duplicate)

            vm.changeSheetName(" Personal ")
            vm.changeSheetColor("#D8749C")
            vm.saveSheet()
            runCurrent()

            assertThat(vm.sheet.value).isNull()
            val created = repo.labels.first().single { it.name == "Personal" }
            assertThat(created.color).isEqualTo("#D8749C")
        }

    @Test
    fun deleteFromSheetIsUndoable() =
        runTest {
            val id = repo.createLabel("Work")
            val vm = LabelEditViewModel(repo, main.dispatcher)
            vm.openEdit(repo.labels.first().single { it.id == id })

            vm.deleteFromSheet()
            runCurrent()

            assertThat(vm.sheet.value).isNull()
            assertThat(repo.labels.first()).isEmpty()
            vm.undoDelete(checkNotNull(vm.pendingUndo.value))
            runCurrent()
            assertThat(repo.labels.first().map { it.id }).containsExactly(id)
        }

    @Test
    fun reorderPersistsOrder() =
        runTest {
            val first = repo.createLabel("First")
            val second = repo.createLabel("Second")
            val third = repo.createLabel("Third")
            val writes = mutableListOf<List<String>>()
            val recording =
                object : NoteRepository by repo {
                    override fun reorderLabels(idsInOrder: List<String>) {
                        writes += idsInOrder
                        repo.reorderLabels(idsInOrder)
                    }
                }
            val vm = LabelEditViewModel(recording, main.dispatcher)

            val expected = listOf(third, first, second)
            vm.reorder(expected)
            assertThat(writes).isEqualTo(listOf(expected))
            assertThat(repo.labels.first().map { it.id }).containsExactlyElementsIn(expected).inOrder()
        }

    @Test
    fun deleteLabelUndoRestoresAttachments() =
        runTest {
            val label = repo.createLabel("Work")
            val other = repo.createLabel("Other")
            repo.setLabelColor(label, "#FFC83D")
            val original = repo.labels.first().single { it.id == label }
            val active = repo.add("Linked #Work", listOf(other))
            val trashed = repo.add("Also linked", listOf(label))
            val unrelated = repo.add("Unrelated", listOf(other))
            repo.delete(listOf(trashed))
            val vm = LabelEditViewModel(repo, main.dispatcher)

            vm.deleteLabel(label)
            runCurrent()
            assertThat(repo.labels.first().map { it.id }).containsExactly(other)
            assertThat(repo.notes.first().flatMap { it.labelIds }).doesNotContain(label)

            vm.undoDelete(checkNotNull(vm.pendingUndo.value))
            runCurrent()
            assertThat(repo.labels.first()).contains(original)
            val notes = repo.notes.first().associateBy { it.id }
            assertThat(notes.getValue(active).labelIds).containsExactly(label, other)
            assertThat(notes.getValue(active).text).isEqualTo("Linked #Work")
            assertThat(notes.getValue(trashed).labelIds).containsExactly(label)
            assertThat(notes.getValue(trashed).deletedAt).isNotNull()
            assertThat(notes.getValue(unrelated).labelIds).containsExactly(other)
            assertThat(vm.pendingUndo.value).isNull()
        }

    private fun failingColor(): NoteRepository =
        object : NoteRepository by repo {
            override suspend fun setLabelColor(
                id: String,
                color: String,
            ): Unit = error("color write failed")
        }

    @Test
    fun colorFailureKeepsSheetOpenWithSaveError() =
        runTest {
            val id = repo.createLabel("Work")
            val vm = LabelEditViewModel(failingColor(), main.dispatcher)
            vm.openEdit(repo.labels.first().single { it.id == id })

            vm.changeSheetColor("#5B92D6")
            vm.saveSheet()
            runCurrent()

            assertThat(vm.sheet.value?.error).isEqualTo(LabelEditError.SaveFailed)
            assertThat(vm.sheet.value?.saving).isFalse()
        }

    @Test
    fun failedNewLabelSheetRetriesTheCreatedLabel() =
        runTest {
            var failColor = true
            val flaky =
                object : NoteRepository by repo {
                    override suspend fun setLabelColor(
                        id: String,
                        color: String,
                    ) {
                        check(!failColor) { "color write failed" }
                        repo.setLabelColor(id, color)
                    }
                }
            val vm = LabelEditViewModel(flaky, main.dispatcher)
            vm.openNew()
            vm.changeSheetName("Home")
            vm.changeSheetColor("#5B92D6")
            vm.saveSheet()
            runCurrent()
            assertThat(vm.sheet.value?.error).isEqualTo(LabelEditError.SaveFailed)
            assertThat(vm.sheet.value?.isNew).isTrue()
            vm.deleteFromSheet()
            runCurrent()
            assertThat(vm.sheet.value).isNotNull()
            assertThat(repo.labels.first().map { it.name }).containsExactly("Home")

            failColor = false
            vm.saveSheet()
            runCurrent()
            assertThat(vm.sheet.value).isNull()
            val saved = repo.labels.first().single()
            assertThat(saved.name).isEqualTo("Home")
            assertThat(saved.color).isEqualTo("#5B92D6")
        }

    @Test
    fun undoIsAvailableJustBeforeFiveSecondsAndGoneAfter() =
        runTest {
            val id = repo.createLabel("Work")
            val vm = LabelEditViewModel(repo, main.dispatcher)
            vm.openEdit(repo.labels.first().single { it.id == id })
            vm.deleteFromSheet()
            runCurrent()

            advanceTimeBy(4_999)
            assertThat(vm.pendingUndo.value).isNotNull()
            advanceTimeBy(2)
            runCurrent()
            assertThat(vm.pendingUndo.value).isNull()
        }
}
