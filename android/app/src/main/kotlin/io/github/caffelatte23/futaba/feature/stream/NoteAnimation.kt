package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.caffelatte23.futaba.core.model.Note

/** Row identity for `animateItem`: the note id, so edits and moves animate instead of re-creating. */
internal fun noteKey(note: Note): String = note.id

/** A note animates in only if the list had already loaded (baseline != null) without it. */
internal fun animatesIn(
    baseline: Set<String>?,
    id: String,
): Boolean = baseline != null && id !in baseline

@Composable
internal fun AnimatedNote(
    id: String,
    baseline: Pair<MutableSet<String>, State<Boolean>>,
    leaving: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val enter = remember { animatesIn(baseline.first.takeIf { baseline.second.value }, id) }
    // Remember it so a row scrolled away and back (or restored) appears without replaying.
    LaunchedEffect(id) { baseline.first.add(id) }
    val visible = remember { MutableTransitionState(!enter) }
    visible.targetState = !leaving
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
