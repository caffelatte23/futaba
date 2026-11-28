package io.github.caffelatte23.futaba.feature.stream

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.NoteFilter
import org.junit.Test

class StreamHeaderTest {
    @Test
    fun streamHeaderShowsLogo() {
        assertThat(streamHeaderShowsLogo(NoteFilter.All)).isTrue()
        assertThat(streamHeaderShowsLogo(NoteFilter.Pinned)).isFalse()
        assertThat(streamHeaderShowsLogo(NoteFilter.Unlabeled)).isFalse()
        assertThat(streamHeaderShowsLogo(NoteFilter.ByLabel("a"))).isFalse()
    }

    @Test
    fun composerHintHasNoEnterWording() {
        assertThat(COMPOSER_HINT).isEqualTo("下書きは自動で保存されます")
        assertThat(COMPOSER_HINT).doesNotContain("Enter")
    }
}
