package io.github.caffelatte23.futaba.core.data

import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.sync.LocalSnapshot
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.time.Instant

class NoteOpsTest {
    private val a = Label("a", "Alpha", DEFAULT_LABEL_COLOR, 0)
    private val b = Label("b", "Beta", DEFAULT_LABEL_COLOR, 1)
    private val manual = Label("m", "Manual", DEFAULT_LABEL_COLOR, 2)

    private fun note(
        text: String,
        labelIds: List<String>,
        linkUrl: String? = null,
        linkTitle: String? = null,
    ) = Note("n", text, labelIds, false, Instant.ofEpochMilli(1), Instant.ofEpochMilli(1), null, linkUrl, linkTitle)

    private fun snapshot(note: Note) =
        LocalSnapshot(mapOf(note.id to note), listOf(a, b, manual).associateBy(Label::id))

    private var counter = 0
    private val newId = { "new${counter++}" }

    @Test
    fun editTextSendsOnlyChangedLabels() {
        val ops = planUpdateText(snapshot(note("x #Alpha", listOf("a", "m"))), "n", "x #Beta", NOW, newId)

        assertThat(ops).containsExactly(
            SyncOp.NotePatch(
                0,
                "n",
                buildJsonObject {
                    put("text", JsonPrimitive("x #Beta"))
                    put("updatedAt", JsonPrimitive(NOW))
                },
                addLabels = listOf("b"),
                removeLabels = listOf("a"),
            ),
        )
    }

    @Test
    fun editTextWithNothingChangedSendsNothing() {
        assertThat(planUpdateText(snapshot(note("x #Alpha", listOf("a"))), "n", "x #Alpha", NOW, newId)).isEmpty()
    }

    @Test
    fun editTextCreatesMissingLabelFirstAndKeepsOrder() {
        val ops = planUpdateText(snapshot(note("x", emptyList())), "n", "x #Gamma", NOW, newId)

        assertThat(ops[0]).isEqualTo(SyncOp.LabelPut(0, "new0", "Gamma", DEFAULT_LABEL_COLOR, 3))
        assertThat((ops[1] as SyncOp.NotePatch).addLabels).containsExactly("new0")
    }

    @Test
    fun editTextThatDropsTheUrlClearsOnlyTheStoredLinkFields() {
        val old = note("see https://e.com/a", emptyList(), linkUrl = "https://e.com/a")
        val patch = planUpdateText(snapshot(old), "n", "plain", NOW, newId).single() as SyncOp.NotePatch

        assertThat(patch.set).isEqualTo(
            buildJsonObject {
                put("text", JsonPrimitive("plain"))
                put("updatedAt", JsonPrimitive(NOW))
                put("linkUrl", JsonNull)
            },
        )
    }

    @Test
    fun addAttachesOnlyKnownExtraLabelsAndCreatesNewNames() {
        val ops =
            planAdd(
                LocalSnapshot(emptyMap(), mapOf("a" to a)),
                "id",
                "t #alpha",
                listOf("a", "bogus"),
                listOf("Z"),
                NOW,
                newId,
            )

        assertThat(ops[0]).isEqualTo(SyncOp.LabelPut(0, "new0", "Z", DEFAULT_LABEL_COLOR, 1))
        val create = ops[1] as SyncOp.NoteCreate
        assertThat(create.labelIds).containsExactly("a", "new0")
        assertThat(create.createdAt).isEqualTo(NOW)
    }

    @Test
    fun textAtTheUtf8ByteLimitIsAcceptedAndOneByteMoreIsRejected() {
        val atLimit = "あ".repeat(166_666) + "aa" // 3-byte characters: 499,998 + 2 = 500,000 bytes
        requireWithinTextLimit(atLimit)

        val over = "あ".repeat(166_666) + "いa"
        assertThrows(NoteTooLargeException::class.java) { requireWithinTextLimit(over) }
        // Fewer characters than the limit but more bytes.
        assertThrows(NoteTooLargeException::class.java) { requireWithinTextLimit("あ".repeat(166_667)) }
    }

    @Test
    fun titleOnlyChangeSendsOnlyTheTitle() {
        val old = note("https://e.com/a", emptyList(), linkUrl = "https://e.com/a", linkTitle = "Old")
        val patch = planLinkTitle(snapshot(old), "n", "https://e.com/a", "New").single() as SyncOp.NotePatch

        assertThat(patch.set.keys).containsExactly("linkTitle")
    }

    @Test
    fun staleOrUnchangedLinkTitleSendsNothing() {
        val old = note("https://e.com/a", emptyList(), linkUrl = "https://e.com/a", linkTitle = "T")

        assertThat(planLinkTitle(snapshot(old), "n", "https://e.com/other", "X")).isEmpty()
        assertThat(planLinkTitle(snapshot(old), "n", "https://e.com/a", "T")).isEmpty()
    }

    @Test
    fun newLabelOrdersStayWithinTheServerLimitsWithoutWrappingAround() {
        val limits = specLimits()
        val max = limits.getValue("labelOrderMax").jsonPrimitive.int
        val min = limits.getValue("labelOrderMin").jsonPrimitive.int
        val top = Label("top", "Top", DEFAULT_LABEL_COLOR, max)
        val snapshot = LocalSnapshot(emptyMap(), mapOf("top" to top))
        val ops = planAdd(snapshot, "id", "#One #Two", emptyList(), emptyList(), NOW, newId)

        val orders = ops.filterIsInstance<SyncOp.LabelPut>().map { it.order }
        assertThat(orders).hasSize(2)
        assertThat(orders.all { it in min..max && it >= top.order }).isTrue()
    }

    @Test
    fun labelPatchSendsOnlyFieldsThatDiffer() {
        val s = LocalSnapshot(emptyMap(), mapOf("a" to Label("a", "Alpha", "red", 0)))
        val set = { name: String, color: String ->
            buildJsonObject {
                put("name", JsonPrimitive(name))
                put("color", JsonPrimitive(color))
            }
        }

        assertThat(planLabelPatch(s, "a", set("Alpha", "red"))).isEmpty()
        assertThat((planLabelPatch(s, "a", set("ALPHA", "red")).single() as SyncOp.LabelPatch).set)
            .isEqualTo(buildJsonObject { put("name", JsonPrimitive("ALPHA")) })
        assertThat((planLabelPatch(s, "a", set("Alpha", "blue")).single() as SyncOp.LabelPatch).set)
            .isEqualTo(buildJsonObject { put("color", JsonPrimitive("blue")) })
        assertThrows(IllegalStateException::class.java) { planLabelPatch(s, "zz", set("x", "y")) }
    }

    private fun specLimits() =
        Json
            .parseToJsonElement(File(System.getProperty("specDir"), "sync.json").readText())
            .jsonObject
            .getValue("limits")
            .jsonObject

    private companion object {
        const val NOW = 1_000L
    }
}
