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
        assertThat(enteringIds(null, setOf("a"))).isEmpty() // first load
        assertThat(enteringIds(setOf("a"), setOf("a", "new"))).containsExactly("new")
        assertThat(enteringIds(setOf("a", "b"), setOf("a"))).isEmpty()
        assertThat(enteringIds(setOf("a"), setOf("a"))).isEmpty() // a later scroll is not an update
    }

    @Test
    fun exitingItemsKeepTheirOldPosition() {
        val merged = keepExiting(listOf("a", "b", "c"), listOf("a", "c"), { it }) { it == "b" }
        assertThat(merged).containsExactly("a", "b", "c").inOrder()
        assertThat(keepExiting(listOf("a", "b"), listOf("b"), { it }) { it == "a" }).containsExactly("a", "b").inOrder()
        // not marked as exiting (e.g. removed by sync): gone at once
        assertThat(keepExiting(listOf("a", "b"), listOf("b"), { it }) { false }).containsExactly("b")
    }
}
