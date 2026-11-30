package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import io.github.caffelatte23.futaba.core.model.Note

/** Row identity for `animateItem`: the note id, so edits and moves animate instead of re-creating. */
internal fun noteKey(note: Note): String = note.id

/** Ids that slide in: those new in this update. Not loaded yet or first load (previous null): nothing. */
internal fun enteringIds(
    previous: Set<String>?,
    current: Set<String>,
    loaded: Boolean,
): Set<String> = if (!loaded || previous == null) emptySet() else current - previous

/**
 * Ids to slide in for the latest list update. Set when the update happens and cleared after one frame, so a
 * row composed later (by scrolling) never animates. A loaded-but-empty list is a real baseline.
 */
@Composable
internal fun rememberEntering(state: StreamUiState): Set<String> {
    val ids =
        remember(state.pinned, state.sections) {
            (state.pinned + state.sections.flatMap { it.notes }).mapTo(HashSet(), Note::id)
        }
    val baseline = remember { arrayOfNulls<Set<String>>(1) }
    val fresh =
        remember(ids, state.notesLoaded) {
            enteringIds(baseline[0], ids, state.notesLoaded).also { if (state.notesLoaded) baseline[0] = ids }
        }
    var consumed by remember(fresh) { mutableStateOf(false) }
    LaunchedEffect(fresh) {
        withFrameNanos { }
        consumed = true
    }
    return if (consumed) emptySet() else fresh
}

/** One note row; slides in from the top when [enter]. Removal is animateItem's fade plus the rows closing up. */
@Composable
internal fun AnimatedNote(
    enter: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val visible = remember { MutableTransitionState(!enter) }
    visible.targetState = true
    AnimatedVisibility(
        visible,
        modifier,
        enter = slideInVertically(NOTE_SLIDE) { -it } + fadeIn(NOTE_FADE),
        exit = ExitTransition.None,
    ) { content() }
}

// ~200ms; Compose skips these itself when the system animator scale is 0.
internal const val NOTE_ANIMATION_MS = 200
internal val NOTE_FADE = tween<Float>(NOTE_ANIMATION_MS)
internal val NOTE_MOVE = tween<IntOffset>(NOTE_ANIMATION_MS)
private val NOTE_SLIDE = tween<IntOffset>(NOTE_ANIMATION_MS)
