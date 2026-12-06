package io.github.caffelatte23.futaba.core.domain

import io.github.caffelatte23.futaba.core.model.Note
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

private const val RECALL_AGE_DAYS = 30L

internal data class RecallPick(
    val noteId: String,
    val date: LocalDate,
) {
    fun noteOn(
        notes: List<Note>,
        now: Instant,
        zone: ZoneId,
    ): Note? {
        if (date != now.atZone(zone).toLocalDate()) return null
        return notes.firstOrNull { it.id == noteId && it.isRecallCandidate(date, zone) }
    }
}

internal fun pickRecall(
    notes: List<Note>,
    now: Instant,
    zone: ZoneId,
    random: Random,
    exclude: String? = null,
): Note? {
    val today = now.atZone(zone).toLocalDate()
    val candidates = notes.filter { it.isRecallCandidate(today, zone) }
    val pool = if (exclude != null && candidates.size > 1) candidates.filterNot { it.id == exclude } else candidates
    return pool.randomOrNull(random)
}

internal fun Note.isRecallCandidate(
    today: LocalDate,
    zone: ZoneId,
): Boolean = deletedAt == null && createdAt.atZone(zone).toLocalDate().isBefore(today.minusDays(RECALL_AGE_DAYS))
