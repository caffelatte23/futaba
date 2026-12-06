package io.github.caffelatte23.futaba.core.domain

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.model.Note
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.random.Random

class RecallTest {
    private val now = Instant.parse("2026-12-06T15:00:00Z")
    private val zone = ZoneId.of("Asia/Tokyo")
    private val random = Random(86)
    private val today = now.atZone(zone).toLocalDate()
    private val old = note("old", 31)
    private val another = note("another", 60)

    @Test
    fun recallPicksOnlyOldLiveNotes() {
        val notes =
            listOf(old, another, note("recent", 29), note("boundary", 30), note("trash", 60).copy(deletedAt = now))

        val picks = List(40) { pickRecall(notes, now, zone, random) }

        assertThat(picks.toSet()).containsExactly(old, another)
    }

    @Test
    fun recallReturnsNullWhenNoCandidates() {
        assertThat(pickRecall(listOf(note("recent", 29)), now, zone, random)).isNull()
        assertThat(pickRecall(emptyList(), now, zone, random)).isNull()
    }

    @Test
    fun refreshAvoidsCurrentNoteWhenPossible() {
        assertThat(pickRecall(listOf(old, another), now, zone, random, exclude = old.id)).isEqualTo(another)
        assertThat(pickRecall(listOf(old), now, zone, random, exclude = old.id)).isEqualTo(old)
    }

    @Test
    fun sameDayKeepsPick() {
        val pick = RecallPick(old.id, today)
        assertThat(pick.noteOn(listOf(another, old), now, zone)).isEqualTo(old)
        assertThat(pick.noteOn(listOf(old), now.minusSeconds(1), zone)).isNull()
        assertThat(pick.noteOn(listOf(another), now, zone)).isNull()
        assertThat(pick.noteOn(listOf(old.copy(deletedAt = now)), now, zone)).isNull()
        assertThat(pick.noteOn(listOf(note(old.id, 29)), now, zone)).isNull()
    }

    private fun note(
        id: String,
        daysAgo: Long,
    ): Note {
        val createdAt = now.minus(daysAgo, ChronoUnit.DAYS)
        return Note(id, id, emptyList(), false, createdAt, createdAt, null)
    }
}
