package io.github.caffelatte23.futaba.core.data.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Same as spec/sync.json and server/src/notes/ops.ts. Discriminator is `type`. */
const val TEXT_LIMIT_BYTES = 500_000

/**
 * `set` of the patches holds only the changed fields. An explicit JSON null (clearing
 * `deletedAt`) must stay in the object, so it is a JsonObject, not a data class of nullables.
 */
@Serializable
sealed interface SyncOp {
    val seq: Long
    val id: String

    @Serializable
    @SerialName("note.create")
    data class NoteCreate(
        override val seq: Long,
        override val id: String,
        val text: String,
        val pinned: Boolean,
        val createdAt: Long,
        val updatedAt: Long,
        val deletedAt: Long?,
        val labelIds: List<String>,
        val linkUrl: String?,
        val linkTitle: String?,
    ) : SyncOp

    @Serializable
    @SerialName("note.patch")
    data class NotePatch(
        override val seq: Long,
        override val id: String,
        val set: JsonObject,
        val addLabels: List<String>,
        val removeLabels: List<String>,
    ) : SyncOp {
        init {
            requireValidSet(set, NOTE_SET)
        }
    }

    @Serializable
    @SerialName("note.purge")
    data class NotePurge(
        override val seq: Long,
        override val id: String,
        val deletedAt: Long,
    ) : SyncOp

    @Serializable
    @SerialName("label.put")
    data class LabelPut(
        override val seq: Long,
        override val id: String,
        val name: String,
        val color: String,
        val order: Int,
    ) : SyncOp

    @Serializable
    @SerialName("label.patch")
    data class LabelPatch(
        override val seq: Long,
        override val id: String,
        val set: JsonObject,
    ) : SyncOp {
        init {
            requireValidSet(set, LABEL_SET)
        }
    }

    @Serializable
    @SerialName("label.delete")
    data class LabelDelete(
        override val seq: Long,
        override val id: String,
    ) : SyncOp
}

private const val MAX_SAFE = 9_007_199_254_740_991L

private enum class Kind { TEXT, FLAG, TIME, NULLABLE_TIME, NULLABLE_TEXT, ORDER }

private val NOTE_SET =
    mapOf(
        "text" to Kind.TEXT,
        "pinned" to Kind.FLAG,
        "updatedAt" to Kind.TIME,
        "deletedAt" to Kind.NULLABLE_TIME,
        "linkUrl" to Kind.NULLABLE_TEXT,
        "linkTitle" to Kind.NULLABLE_TEXT,
    )
private val LABEL_SET = mapOf("name" to Kind.TEXT, "color" to Kind.TEXT, "order" to Kind.ORDER)

/** Mirrors server partial(): allowed keys only, right primitive type, null only where allowed. */
private fun requireValidSet(
    set: JsonObject,
    allowed: Map<String, Kind>,
) {
    for ((key, value) in set) {
        val kind = requireNotNull(allowed[key]) { "unknown field: $key" }
        val nullable = kind == Kind.NULLABLE_TIME || kind == Kind.NULLABLE_TEXT
        if (value is JsonNull) {
            require(nullable) { "$key must not be null" }
            continue
        }
        require(value is JsonPrimitive) { "$key must be a primitive" }
        val ok =
            when (kind) {
                Kind.TEXT, Kind.NULLABLE_TEXT -> {
                    value.isString
                }

                Kind.FLAG -> {
                    !value.isString && value.booleanOrNull != null
                }

                Kind.TIME, Kind.NULLABLE_TIME -> {
                    !value.isString &&
                        value.longOrNull?.let { it in -MAX_SAFE..MAX_SAFE } == true
                }

                Kind.ORDER -> {
                    !value.isString && value.intOrNull != null
                }
            }
        require(ok) { "invalid value for $key" }
    }
}
