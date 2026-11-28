package io.github.caffelatte23.futaba.feature.labels

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.caffelatte23.futaba.core.data.DeletedLabel
import io.github.caffelatte23.futaba.core.data.DuplicateLabelNameException
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.core.domain.labelUsage
import io.github.caffelatte23.futaba.core.model.Label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext

private const val UNDO_WINDOW_MS = 5_000L

enum class LabelEditError { Blank, Duplicate, SaveFailed }

data class LabelSheetState(
    val id: String? = null,
    /** Fixed when the sheet opens; [id] may be set later for a retry without turning a new sheet into an edit. */
    val isNew: Boolean = true,
    val name: String = "",
    val color: String = "",
    val error: LabelEditError? = null,
    val saving: Boolean = false,
    internal val original: Label? = null,
)

@Immutable
data class LabelEditContent(
    val labels: List<Label> = emptyList(),
    val usage: Map<String, Int> = emptyMap(),
)

class PendingLabelUndo internal constructor(
    internal val deleted: List<DeletedLabel>,
)

@HiltViewModel
@Suppress("TooManyFunctions") // Screen actions are owned by its navigation-entry ViewModel.
class LabelEditViewModel
    internal constructor(
        private val repo: NoteRepository,
        workContext: CoroutineContext,
    ) : ViewModel() {
        @Inject
        @Suppress("InjectDispatcher") // Counts run off the UI thread; unit tests use the other constructor.
        constructor(repo: NoteRepository) : this(repo, Dispatchers.Default)

        val content =
            combine(repo.labels, repo.notes) { labels, notes ->
                LabelEditContent(labels, labelUsage(notes))
            }.flowOn(workContext).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), LabelEditContent())

        private val _sheet = MutableStateFlow<LabelSheetState?>(null)
        val sheet = _sheet.asStateFlow()

        private val _pendingUndo = MutableStateFlow<PendingLabelUndo?>(null)
        val pendingUndo = _pendingUndo.asStateFlow()

        private val _operationFailed = MutableStateFlow(false)
        val operationFailed = _operationFailed.asStateFlow()

        private val deleting = mutableSetOf<String>()

        fun openNew() {
            if (_sheet.value?.saving != true) _sheet.value = LabelSheetState()
        }

        fun openEdit(label: Label) {
            if (_sheet.value?.saving != true) {
                _sheet.value =
                    LabelSheetState(label.id, isNew = false, name = label.name, color = label.color, original = label)
            }
        }

        /** The single place that decides whether the sheet may close; a save in flight keeps it open. */
        fun canDismissSheet(): Boolean = _sheet.value?.saving != true

        fun dismissSheet() {
            if (canDismissSheet()) _sheet.value = null
        }

        fun changeSheetName(text: String) = editSheet { it.copy(name = text, error = null) }

        fun changeSheetColor(color: String) = editSheet { it.copy(color = color) }

        private fun editSheet(change: (LabelSheetState) -> LabelSheetState) =
            _sheet.update { if (it == null || it.saving) it else change(it) }

        fun saveSheet() {
            _sheet.value?.takeUnless { it.saving }?.let { sheet ->
                val name = sheet.name.trim()
                if (name.isBlank()) {
                    _sheet.value = sheet.copy(error = LabelEditError.Blank)
                } else {
                    _sheet.value = sheet.copy(error = null, saving = true)
                    viewModelScope.launch { _sheet.value = persist(sheet, name) }
                }
            }
        }

        /**
         * Returns the sheet to show afterwards: null once saved, otherwise the sheet with the error.
         * Steps that already succeeded are folded into the sheet's original, so a retry repeats only the rest.
         */
        @Suppress("TooGenericExceptionCaught") // The repository can fail while queuing a local write.
        private suspend fun persist(
            sheet: LabelSheetState,
            name: String,
        ): LabelSheetState? {
            var shown = sheet
            return try {
                var target = sheet.original
                if (target == null) {
                    val id = repo.createLabel(name, reuseExisting = false)
                    target = Label(id, name, "", 0)
                    shown = sheet.copy(id = id, original = target)
                } else if (name != target.name) {
                    repo.renameLabel(target.id, name)
                    target = target.copy(name = name)
                    shown = sheet.copy(original = target)
                }
                if (sheet.color != target.color) repo.setLabelColor(target.id, sheet.color)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: DuplicateLabelNameException) {
                shown.copy(error = LabelEditError.Duplicate)
            } catch (_: Exception) {
                shown.copy(error = LabelEditError.SaveFailed)
            }
        }

        fun deleteFromSheet() {
            _sheet.value?.takeUnless { it.saving || it.isNew }?.id?.let { id ->
                _sheet.value = null
                deleteLabel(id)
            }
        }

        fun reorder(ids: List<String>) = repo.reorderLabels(ids)

        fun deleteLabel(id: String) {
            if (!deleting.add(id)) return
            runLabelOperation {
                try {
                    val snapshot = repo.deleteLabelForUndo(id)
                    val undo = PendingLabelUndo(_pendingUndo.value?.deleted.orEmpty() + snapshot)
                    _pendingUndo.value = undo
                    viewModelScope.launch {
                        delay(UNDO_WINDOW_MS)
                        _pendingUndo.compareAndSet(undo, null)
                    }
                } finally {
                    deleting.remove(id)
                }
            }
        }

        fun undoDelete(undo: PendingLabelUndo) {
            if (!_pendingUndo.compareAndSet(undo, null)) return
            runLabelOperation {
                undo.deleted.forEach { repo.restoreLabel(it) }
            }
        }

        fun clearOperationError() {
            _operationFailed.value = false
        }

        @Suppress("TooGenericExceptionCaught") // The repository can fail while queuing a local write.
        private fun runLabelOperation(operation: suspend () -> Unit) {
            viewModelScope.launch {
                try {
                    operation()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _operationFailed.value = true
                }
            }
        }
    }
