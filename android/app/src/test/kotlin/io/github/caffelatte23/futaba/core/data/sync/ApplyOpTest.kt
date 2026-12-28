package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertWithMessage
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import java.io.File
import java.time.Instant

class ApplyOpTest {
    @Test
    fun sharedCases() {
        val spec = Json.parseToJsonElement(File(System.getProperty("specDir"), "sync.json").readText()).jsonObject
        val cases = spec.getValue("cases").jsonArray
        assertWithMessage("cases").that(cases).isNotEmpty()
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val ops = case.getValue("ops").jsonArray.map { Json.decodeFromJsonElement(SyncOp.serializer(), it) }
            val actual = ops.fold(load(case.getValue("initial").jsonObject)) { s, op -> applyOp(s, op) }
            assertWithMessage(name).that(dump(actual)).isEqualTo(dump(load(case.getValue("expected").jsonObject)))
        }
    }

    private fun load(state: JsonObject): LocalSnapshot {
        val rows = state.getValue("notes").jsonArray.map { it.jsonObject }
        val labels = state.getValue("labels").jsonArray.map { it.jsonObject }

        fun str(
            row: JsonObject,
            key: String,
        ) = row.getValue(key).let { if (it is JsonNull) null else it.jsonPrimitive.content }

        fun ms(
            row: JsonObject,
            key: String,
        ) = row.getValue(key).let { if (it is JsonNull) null else Instant.ofEpochMilli(it.jsonPrimitive.long) }
        val id = { row: JsonObject -> row.getValue("id").jsonPrimitive.content }
        return LocalSnapshot(
            notes =
                rows.filter { !it.getValue("purged").jsonPrimitive.boolean }.associate {
                    id(it) to
                        Note(
                            id = id(it),
                            text = str(it, "text")!!,
                            labelIds = it.getValue("labelIds").jsonArray.map { l -> l.jsonPrimitive.content },
                            pinned = it.getValue("pinned").jsonPrimitive.boolean,
                            createdAt = ms(it, "createdAt")!!,
                            updatedAt = ms(it, "updatedAt")!!,
                            deletedAt = ms(it, "deletedAt"),
                            linkUrl = str(it, "linkUrl"),
                            linkTitle = str(it, "linkTitle"),
                        )
                },
            labels =
                labels.filter { !it.getValue("deleted").jsonPrimitive.boolean }.associate {
                    val order = it.getValue("order").jsonPrimitive.int
                    id(it) to Label(id(it), str(it, "name")!!, str(it, "color")!!, order)
                },
            purgedNoteIds = rows.filter { it.getValue("purged").jsonPrimitive.boolean }.map(id).toSet(),
            deletedLabelIds =
                labels
                    .filter { it.getValue("deleted").jsonPrimitive.boolean }
                    .map(id)
                    .toSet(),
        )
    }

    private fun dump(s: LocalSnapshot): JsonElement =
        JsonArray(
            (s.notes.keys + s.purgedNoteIds).sorted().map { s.notes[it]?.toString()?.let(::str) ?: str("purged $it") } +
                (s.labels.keys + s.deletedLabelIds).sorted().map {
                    s.labels[it]?.toString()?.let(::str)
                        ?: str("deleted $it")
                },
        )

    private fun str(value: String) = kotlinx.serialization.json.JsonPrimitive(value)
}
