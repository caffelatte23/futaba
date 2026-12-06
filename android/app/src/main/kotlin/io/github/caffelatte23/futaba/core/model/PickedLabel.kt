package io.github.caffelatte23.futaba.core.model

/** A label chosen in the composer: an existing one, or a name that is created only when the note is sent. */
sealed interface PickedLabel {
    data class Existing(
        val id: String,
    ) : PickedLabel

    data class New(
        val name: String,
    ) : PickedLabel
}
