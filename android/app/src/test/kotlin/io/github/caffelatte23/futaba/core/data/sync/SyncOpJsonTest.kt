package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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
    fun labelOrderBoundsMatchSharedSpec() {
        val limits = spec().getValue("limits").jsonObject
        val min = limits.getValue("labelOrderMin").jsonPrimitive.long
        val max = limits.getValue("labelOrderMax").jsonPrimitive.long
        assertThat(min).isEqualTo(Int.MIN_VALUE.toLong())
        assertThat(max).isEqualTo(Int.MAX_VALUE.toLong())
        val put = { order: Long -> """{"type":"label.put","seq":1,"id":"a","name":"x","color":"","order":$order}""" }
        val patch = { order: Long -> """{"type":"label.patch","seq":1,"id":"a","set":{"order":$order}}""" }

        for (json in listOf(put, patch)) {
            for (ok in listOf(min, max)) Json.decodeFromString<SyncOp>(json(ok))
            for (bad in listOf(min - 1, max + 1)) {
                assertThat(runCatching { Json.decodeFromString<SyncOp>(json(bad)) }.exceptionOrNull())
                    .isInstanceOf(IllegalArgumentException::class.java)
            }
        }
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

    private fun patch(set: String) =
        """{"type":"note.patch","seq":1,"id":"n","set":$set,"addLabels":[],"removeLabels":[]}"""

    @Test
    fun invalidPatchSetIsRejected() {
        val bad =
            listOf(
                patch("""{"createdAt":1}"""),
                patch("""{"text":null}"""),
                patch("""{"text":1}"""),
                patch("""{"pinned":"true"}"""),
                patch("""{"updatedAt":null}"""),
                patch("""{"updatedAt":1.5}"""),
                patch("""{"deletedAt":"1"}"""),
                patch("""{"deletedAt":9007199254740992}"""),
                patch("""{"linkUrl":5}"""),
                """{"type":"label.patch","seq":1,"id":"a","set":{"id":"b"}}""",
                """{"type":"label.patch","seq":1,"id":"a","set":{"name":null}}""",
                """{"type":"label.patch","seq":1,"id":"a","set":{"order":1.5}}""",
                """{"type":"label.patch","seq":1,"id":"a","set":{"order":2147483648}}""",
                """{"type":"label.put","seq":1,"id":"a","name":"x","color":"#fff","order":2147483648}""",
            )
        for (json in bad) {
            assertWithMessage(json)
                .that(runCatching { Json.decodeFromString<SyncOp>(json) }.exceptionOrNull())
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun validPatchSetKeepsExplicitNulls() {
        val json = patch("""{"deletedAt":null,"linkUrl":null,"linkTitle":"t","updatedAt":9007199254740991}""")
        assertThat(Json.parseToJsonElement(Json.encodeToString(Json.decodeFromString<SyncOp>(json))))
            .isEqualTo(Json.parseToJsonElement(json))
    }
}
