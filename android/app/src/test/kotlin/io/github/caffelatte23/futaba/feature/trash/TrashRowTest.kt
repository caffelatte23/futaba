package io.github.caffelatte23.futaba.feature.trash

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Duration
import java.time.Instant

class TrashRowTest {
    @Test
    fun rowShowsDaysLeft() {
        val now = Instant.parse("2026-11-28T12:00:00Z")

        assertThat(trashDaysLeft(now.minus(Duration.ofDays(7)), now)).isEqualTo(23)
        assertThat(trashDaysLeft(now.minus(Duration.ofHours(23)), now)).isEqualTo(30)
        assertThat(trashDaysLeft(now.minus(Duration.ofDays(31)), now)).isEqualTo(0)
        assertThat(trashDaysLeft(now.plusSeconds(1), now)).isEqualTo(30)
    }

    @Test
    fun actionNamesUseFirstTenCharacters() {
        assertThat(trashNotePreview("あいうえおかきくけこさし")).isEqualTo("あいうえおかきくけこ")
        assertThat(trashNotePreview("あいうえおかきくけ🌱こ")).isEqualTo("あいうえおかきくけ🌱")
        assertThat(trashNotePreview("メモ")).isEqualTo("メモ")
    }
}
