package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.caffelatte23.futaba.core.model.Note

/** Row identity for `animateItem`: the note id, so edits and moves animate instead of re-creating. */
internal fun noteKey(note: Note): String = note.id

/** Ids that slide in: those new in this update. Null previous = first load, nothing animates. */
internal fun enteringIds(
    previous: Set<String>?,
    current: Set<String>,
): Set<String> = if (previous == null) emptySet() else current - previous

/**
 * Re-inserts items of [old] that are gone from [new] but still [keep]-marked (exiting), after their old
 * predecessor, so they can finish their exit animation in place.
 */
internal fun <T> keepExiting(
    old: List<T>,
    new: List<T>,
    id: (T) -> String,
    keep: (T) -> Boolean,
): List<T> {
    val out = new.toMutableList()
    val have = new.mapTo(HashSet(), id)
    old.forEachIndexed { i, item ->
        if (id(item) !in have && keep(item)) {
            val at =
                old
                    .subList(0, i)
                    .asReversed()
                    .firstNotNullOfOrNull { p -> out.indexOfFirst { id(it) == id(p) }.takeIf { it >= 0 } }
                    ?.plus(1) ?: 0
            out.add(at, item)
            have += id(item)
        }
    }
    return out
}

/** Deleted ids still shrinking away (the delete and its undo were issued at tap time), and how to forget them. */
@Immutable
internal class ExitingNotes(
    val ids: Set<String>,
    val drop: (Set<String>) -> Unit,
)

@Immutable
internal class NoteRows(
    val pinned: List<Note>,
    val sections: List<DaySection>,
    private val ids: Set<String>,
    private val entering: Set<String>,
    private val exiting: Set<String>,
) {
    fun motion(id: String) = NoteMotion(enter = id in entering, exiting = id in exiting, inList = id in ids)
}

internal class NoteMotion(
    val enter: Boolean,
    val exiting: Boolean,
    val inList: Boolean,
)

/** What the list showed last time; lets exiting rows stay where they were. */
private class ListMemory {
    var ids: Set<String>? = null
    var restored: Set<String> = emptySet()
    var pinned: List<Note> = emptyList()
    var sections: List<DaySection> = emptyList()
}

/** The rows to draw: the live list plus deleted notes that are still shrinking out in their old place. */
@Composable
internal fun rememberRows(
    state: StreamUiState,
    exiting: ExitingNotes,
): NoteRows {
    val gone = exiting.ids
    val ids =
        remember(state.pinned, state.sections) {
            (state.pinned + state.sections.flatMap { it.notes }).mapTo(HashSet(), Note::id)
        }
    val memory = remember { ListMemory() }
    // Decided once per data update, so a row scrolled into view later never animates.
    val entering =
        remember(ids) {
            val before = memory.ids
            if (state.notesLoaded) memory.ids = ids
            memory.restored = before?.let { b -> gone.filterTo(HashSet()) { it in ids && it !in b } }.orEmpty()
            if (state.notesLoaded) enteringIds(before, ids) else emptySet()
        }
    // Undo brought it back while it was still marked: show it normally again.
    val drop by rememberUpdatedState(exiting.drop)
    LaunchedEffect(ids) { if (memory.restored.isNotEmpty()) drop(memory.restored) }
    return remember(state.pinned, state.sections, gone) {
        val pinned = keepExiting(memory.pinned, state.pinned, Note::id) { it.id in gone }
        val sections =
            keepExiting(memory.sections, state.sections, { it.date.toString() }) { s -> s.notes.any { it.id in gone } }
                .map { sec ->
                    val old = memory.sections.find { it.date == sec.date } ?: return@map sec
                    val cur =
                        state.sections
                            .find { it.date == sec.date }
                            ?.notes
                            .orEmpty()
                    sec.copy(notes = keepExiting(old.notes, cur, Note::id) { it.id in gone })
                }
        memory.pinned = pinned
        memory.sections = sections
        NoteRows(pinned, sections, ids, entering, gone)
    }
}

/** One note row; once it has shrunk away and the list dropped it, [onDrop] forgets it. */
@Composable
internal fun AnimatedNote(
    motion: NoteMotion,
    onDrop: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val visible = remember { MutableTransitionState(!motion.enter) }
    visible.targetState = !motion.exiting
    val done = visible.isIdle && !visible.currentState
    val drop by rememberUpdatedState(onDrop)
    LaunchedEffect(done, motion.inList) { if (done && !motion.inList) drop() }
    AnimatedVisibility(
        visible,
        modifier,
        enter = slideInVertically(NOTE_SLIDE) { -it } + fadeIn(NOTE_FADE),
        exit = shrinkVertically(NOTE_SHRINK) + fadeOut(NOTE_FADE),
    ) { content() }
}

// ~200ms; Compose skips these itself when the system animator scale is 0.
internal const val NOTE_ANIMATION_MS = 200
internal val NOTE_FADE = tween<Float>(NOTE_ANIMATION_MS)
internal val NOTE_MOVE = tween<IntOffset>(NOTE_ANIMATION_MS)
private val NOTE_SLIDE = tween<IntOffset>(NOTE_ANIMATION_MS)
private val NOTE_SHRINK = tween<IntSize>(NOTE_ANIMATION_MS)
