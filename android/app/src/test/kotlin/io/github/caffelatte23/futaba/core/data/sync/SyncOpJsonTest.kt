package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import java.io.File

class SyncOpJsonTest {
    private fun spec() = Json.parseToJsonElement(File(System.getProperty("specDir"), "sync.json").readText()).jsonObject

    @Test
    fun textLimitMatchesSharedSpec() {
        assertThat(
            spec()
                .getValue("limits")
                .jsonObject
                .getValue("textBytes")
                .jsonPrimitive.int,
        ).isEqualTo(TEXT_LIMIT_BYTES)
    }

    @Test
    fun patchOmitsUntouchedFieldsInJson() {
        val op: SyncOp = SyncOp.NotePatch(1, "n", buildJsonObject { put("pinned", true) }, listOf("a"), emptyList())
        assertThat(Json.parseToJsonElement(Json.encodeToString(op))).isEqualTo(
            Json.parseToJsonElement(
                """{"type":"note.patch","seq":1,"id":"n","set":{"pinned":true},"addLabels":["a"],"removeLabels":[]}""",
            ),
        )
    }

    @Test
    fun explicitNullIsSent() {
        val op: SyncOp =
            SyncOp.NotePatch(
                2,
                "n",
                buildJsonObject { put("deletedAt", JsonNull) },
                emptyList(),
                emptyList(),
            )
        assertThat(Json.encodeToString(op)).contains(""""set":{"deletedAt":null}""")
        val create: SyncOp = SyncOp.NoteCreate(3, "n", "t", false, 1, 2, null, emptyList(), null, null)
        assertThat(Json.parseToJsonElement(Json.encodeToString(create))).isEqualTo(
            Json.parseToJsonElement(
                """{"type":"note.create","seq":3,"id":"n","text":"t","pinned":false,"createdAt":1,"updatedAt":2,""" +
                    """"deletedAt":null,"labelIds":[],"linkUrl":null,"linkTitle":null}""",
            ),
        )
    }

    @Test
    fun decodesServerShape() {
        val cases =
            listOf(
                """{"type":"note.purge","seq":4,"id":"n","deletedAt":9}""" to SyncOp.NotePurge(4, "n", 9),
                """{"type":"label.put","seq":5,"id":"a","name":"x","color":"#fff","order":2}""" to
                    SyncOp.LabelPut(5, "a", "x", "#fff", 2),
                """{"type":"label.patch","seq":6,"id":"a","set":{"name":"y"}}""" to
                    SyncOp.LabelPatch(6, "a", buildJsonObject { put("name", JsonPrimitive("y")) }),
                """{"type":"label.delete","seq":7,"id":"a"}""" to SyncOp.LabelDelete(7, "a"),
            )
        for ((json, op) in cases) {
            assertThat(Json.decodeFromString<SyncOp>(json)).isEqualTo(op)
            assertThat(Json.parseToJsonElement(Json.encodeToString(op))).isEqualTo(Json.parseToJsonElement(json))
        }
    }
}
