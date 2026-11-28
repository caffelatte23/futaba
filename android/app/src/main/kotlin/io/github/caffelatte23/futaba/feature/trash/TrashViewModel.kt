package io.github.caffelatte23.futaba.feature.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.core.domain.filterNotes
import io.github.caffelatte23.futaba.core.model.Note
import io.github.caffelatte23.futaba.core.model.NoteFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext

@HiltViewModel
class TrashViewModel
    internal constructor(
        private val repo: NoteRepository,
        private val workContext: CoroutineContext,
        private val deleteNotes: suspend (List<Note>) -> Unit,
    ) : ViewModel() {
        @Inject
        @Suppress("InjectDispatcher") // Filtering runs off the UI thread; tests use the other constructor.
        constructor(repo: NoteRepository, deletion: TrashDeletion) : this(repo, Dispatchers.Default, deletion::delete)

        private val _deleting = MutableStateFlow(false)
        val deleting = _deleting.asStateFlow()
        private val _deleteFailed = MutableStateFlow(false)
        val deleteFailed = _deleteFailed.asStateFlow()
        private val requestedRestores = mutableMapOf<String, Instant>()

        val notes =
            repo.notes
                .map { filterNotes(it, NoteFilter.Trash) }
                .flowOn(workContext)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())

        fun restore(note: Note) {
            if (_deleting.value) return
            val deletedAt = note.deletedAt ?: return
            requestedRestores[note.id] = deletedAt
            repo.restore(listOf(note.id))
        }

        @Suppress("TooGenericExceptionCaught") // A deletion may fail while checking the local cache or on the server.
        fun deleteForever(targets: List<Note>) {
            if (_deleting.value) return
            val candidates = targets.filter { it.deletedAt != null && requestedRestores[it.id] != it.deletedAt }
            if (candidates.isEmpty()) return
            _deleting.value = true
            _deleteFailed.value = false
            viewModelScope.launch(workContext) {
                try {
                    deleteNotes(candidates)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _deleteFailed.value = true
                } finally {
                    _deleting.value = false
                }
            }
        }
    }
