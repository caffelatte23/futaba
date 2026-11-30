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

class AnimatesInTest {
    @Test
    fun onlyNotesMissingFromTheLoadedBaselineAnimateIn() {
        assertThat(animatesIn(null, "a")).isFalse() // not loaded yet
        assertThat(animatesIn(setOf("a"), "a")).isFalse()
        assertThat(animatesIn(setOf("a"), "new")).isTrue()
    }
}
