package io.github.caffelatte23.futaba.feature.stream

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.Note
import org.junit.Test
import java.time.Instant

class NoteKeyTest {
    private fun note(
        id: String,
        text: String,
        pinned: Boolean = false,
    ) = Note(id, text, emptyList(), pinned, Instant.EPOCH, Instant.EPOCH, null)

    @Test
    fun noteItemsHaveStableKeys() {
        // animateItem() tracks rows by key: edits, pinning and moves must not change it.
        assertThat(noteKey(note("a", "before"))).isEqualTo(noteKey(note("a", "after", pinned = true)))
        assertThat(noteKey(note("a", "x"))).isNotEqualTo(noteKey(note("b", "x")))
        assertThat(noteKey(note("a", "x"))).isEqualTo("a")
    }
}

class NoteAnimationTest {
    @Test
    fun enteringIdsAreDecidedWhenTheListUpdates() {
        assertThat(enteringIds(null, setOf("a"), loaded = true)).isEmpty() // first load
        assertThat(enteringIds(setOf("a"), setOf("a", "new"), loaded = true)).containsExactly("new")
        assertThat(enteringIds(setOf("a", "b"), setOf("a"), loaded = true)).isEmpty()
        assertThat(enteringIds(setOf("a"), setOf("a"), loaded = true)).isEmpty() // a later scroll is not an update
        // loaded-empty is a baseline
        assertThat(enteringIds(emptySet(), setOf("first"), loaded = true)).containsExactly("first")
        assertThat(enteringIds(null, emptySet(), loaded = true)).isEmpty()
        assertThat(enteringIds(setOf("a"), setOf("a", "b"), loaded = false)).isEmpty() // placeholder list
    }
}
