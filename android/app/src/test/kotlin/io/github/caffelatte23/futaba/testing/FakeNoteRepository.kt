package io.github.caffelatte23.futaba.testing

import io.github.caffelatte23.futaba.core.data.DEFAULT_LABEL_COLOR
import io.github.caffelatte23.futaba.core.data.DeletedLabel
import io.github.caffelatte23.futaba.core.data.DuplicateLabelNameException
import io.github.caffelatte23.futaba.core.data.NoteRepository
import io.github.caffelatte23.futaba.core.domain.LinkChange
import io.github.caffelatte23.futaba.core.domain.distinctLabelNames
import io.github.caffelatte23.futaba.core.domain.firstUrl
import io.github.caffelatte23.futaba.core.domain.linkChange
import io.github.caffelatte23.futaba.core.domain.parseHashtags
import io.github.caffelatte23.futaba.core.domain.resolveLabels
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Duration
import java.time.Instant

/** In-memory [NoteRepository] with the same label semantics as production (`#` parsing, case-insensitive reuse). */
@Suppress("TooManyFunctions") // mirrors the NoteRepository contract
class FakeNoteRepository(
    private val clock: () -> Instant = Instant::now,
) : NoteRepository {
    private val noteState = MutableStateFlow<List<Note>>(emptyList())
    private val labelState = MutableStateFlow<List<Label>>(emptyList())
    private var nextId = 0

    override val notes: Flow<List<Note>> = noteState
    override val labels: Flow<List<Label>> = labelState.map { it.sortedBy(Label::order) }
    override val pendingWrites: Flow<Int> = flowOf(0)

    /** Ids passed to `setLinkTitle` calls that were accepted. */
    val setLinkTitleCalls = mutableListOf<String>()

    fun noteById(id: String) = noteState.value.firstOrNull { it.id == id }

    /** Every `setLabels` call, in order, so tests can assert a bulk edit is one call. */
    val setLabelsCalls = mutableListOf<SetLabelsCall>()

    data class SetLabelsCall(
        val ids: List<String>,
        val add: List<String>,
        val remove: List<String>,
    )

    private fun isKnown(labelId: String) = labelState.value.any { it.id == labelId }

    private fun newId() = "id${nextId++}"

    private fun resolveIds(
        text: String,
        extraNames: List<String> = emptyList(),
    ): List<String> {
        val resolved = resolveLabels(distinctLabelNames(parseHashtags(text) + extraNames), labelState.value)
        return resolved.existingIds + resolved.newNames.map(::createLabelNow)
    }

    private fun mapNotes(
        ids: List<String>,
        transform: (Note) -> Note,
    ) = noteState.update { list -> list.map { if (it.id in ids) transform(it) else it } }

    override fun add(
        text: String,
        extraLabelIds: List<String>,
        newLabelNames: List<String>,
    ): String {
        val id = newId()
        val now = clock()
        val labelIds = (resolveIds(text, newLabelNames) + extraLabelIds.filter(::isKnown)).distinct()
        noteState.update { listOf(Note(id, text, labelIds, false, now, now, null)) + it }
        return id
    }

    override fun updateText(
        id: String,
        text: String,
    ) {
        noteState.value.firstOrNull { it.id == id }?.let { old ->
            val manual = old.labelIds - resolveLabels(parseHashtags(old.text), labelState.value).existingIds.toSet()
            val labelIds = (resolveIds(text) + manual.filter(::isKnown)).distinct()
            val dropLink =
                linkChange(text, old.linkUrl, old.linkTitle).let {
                    it is LinkChange.Clear ||
                        it is LinkChange.Fetch
                }
            mapNotes(listOf(id)) {
                it.copy(
                    text = text,
                    labelIds = labelIds,
                    updatedAt = clock(),
                    linkUrl = it.linkUrl.takeUnless { dropLink },
                    linkTitle = it.linkTitle.takeUnless { dropLink },
                )
            }
        }
    }

    /** The signed-in user of this fake. */
    val uid = "fake-uid"

    override suspend fun linkTarget(
        uid: String,
        id: String,
    ): String? = noteById(id)?.takeIf { uid == this.uid && it.deletedAt == null }?.let { firstUrl(it.text) }

    override suspend fun setLinkTitle(
        uid: String,
        id: String,
        url: String,
        title: String,
    ) {
        if (linkTarget(uid, id) != url) return
        setLinkTitleCalls += id
        mapNotes(listOf(id)) { it.copy(linkUrl = url, linkTitle = title) }
    }

    override fun setLabels(
        ids: List<String>,
        add: List<String>,
        remove: List<String>,
    ) = mapNotes(ids.also { setLabelsCalls += SetLabelsCall(ids, add, remove) }) { n ->
        n.copy(
            labelIds =
                (n.labelIds + add)
                    .filter {
                        isKnown(it) && it !in remove
                    }.distinct(),
            updatedAt = clock(),
        )
    }

    override fun setPinned(
        id: String,
        pinned: Boolean,
    ) = mapNotes(listOf(id)) { it.copy(pinned = pinned, updatedAt = clock()) }

    override fun delete(ids: List<String>) = mapNotes(ids) { it.copy(deletedAt = clock()) }

    override fun restore(ids: List<String>) = mapNotes(ids) { it.copy(deletedAt = null) }

    override suspend fun note(id: String): Note? = noteById(id)

    val purgeCalls = mutableListOf<List<Note>>()

    override suspend fun purge(notes: List<Note>) {
        purgeCalls.add(notes)
        val targets = notes.associate { it.id to it.deletedAt }
        noteState.update { current ->
            current.filterNot { it.deletedAt != null && it.deletedAt == targets[it.id] }
        }
    }

    override suspend fun purgeTrash(now: Instant) {
        val limit = now.minus(Duration.ofDays(TRASH_DAYS))
        noteState.update { list -> list.filterNot { n -> n.deletedAt?.isBefore(limit) == true } }
    }

    override suspend fun createLabel(
        name: String,
        reuseExisting: Boolean,
    ): String {
        if (!reuseExisting && labelState.value.any { it.name.equals(name, ignoreCase = true) }) {
            throw DuplicateLabelNameException()
        }
        return createLabelNow(name)
    }

    private fun createLabelNow(name: String): String {
        labelState.value.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it.id }
        val id = newId()
        val order = (labelState.value.maxOfOrNull(Label::order) ?: -1) + 1
        labelState.update { it + Label(id, name, DEFAULT_LABEL_COLOR, order) }
        return id
    }

    private fun mapLabel(
        id: String,
        transform: (Label) -> Label,
    ) = labelState.update { list -> list.map { if (it.id == id) transform(it) else it } }

    override suspend fun renameLabel(
        id: String,
        name: String,
    ) {
        if (labelState.value.any { it.id != id && it.name.equals(name, ignoreCase = true) }) {
            throw DuplicateLabelNameException()
        }
        mapLabel(id) { it.copy(name = name) }
    }

    override suspend fun setLabelColor(
        id: String,
        color: String,
    ) = mapLabel(id) { it.copy(color = color) }

    override fun reorderLabels(idsInOrder: List<String>) =
        labelState.update { list ->
            list.map { l ->
                l.copy(
                    order =
                        idsInOrder.indexOf(l.id).takeIf { it >= 0 } ?: l.order,
                )
            }
        }

    override fun deleteLabel(id: String) {
        labelState.update { list -> list.filterNot { it.id == id } }
        noteState.update { list -> list.map { it.copy(labelIds = it.labelIds - id) } }
    }

    override suspend fun deleteLabelForUndo(id: String): DeletedLabel {
        val label = labelState.value.first { it.id == id }
        val noteIds = noteState.value.filter { id in it.labelIds }.map(Note::id)
        deleteLabel(id)
        return DeletedLabel(label, noteIds)
    }

    override suspend fun restoreLabel(deleted: DeletedLabel) {
        val label = deleted.label
        labelState.update { labels -> labels.filterNot { it.id == label.id } + label }
        mapNotes(deleted.noteIds) { it.copy(labelIds = (it.labelIds + label.id).distinct()) }
    }

    private companion object {
        const val TRASH_DAYS = 30L
    }
}
