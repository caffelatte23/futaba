package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.data.SharedSnippet
import io.github.caffelatte23.futaba.core.designsystem.FutabaMono
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.PickedLabel

/** Label suggestions with their usage counts; wrapped so Compose can skip recomposition. */
@Immutable
data class Suggestions(
    val labels: List<Label>,
    val usage: Map<String, Int>,
)

/** The 「ラベル」 button and chips above the input; wrapped so Compose can skip recomposition. */
@Immutable
data class ComposerLabels(
    val picked: List<PickedLabel>,
    val names: LabelNames,
    val onOpen: () -> Unit,
    val onRemove: (PickedLabel) -> Unit,
)

/** The text field state plus the focus handle the screen needs to drive it. */
class ComposerState(
    initial: String,
    val enabled: Boolean,
    hydratedThrough: Long = 0L,
) {
    val text = TextFieldState(initial, TextRange(initial.length))
    val focusRequester = FocusRequester()
    private var lastFieldText = initial
    var sharedThrough = hydratedThrough
        private set

    /** The field content, or null while the composer is not yet initialized from the saved draft. */
    fun textIfReady(): String? = if (enabled) text.text.toString() else null

    /** Merges pending shares into the live field before reporting its latest edit. */
    fun takeDraftEdit(snippets: List<SharedSnippet>): String? {
        if (!enabled) return null
        val unseen = snippets.dropWhile { it.seq <= sharedThrough }
        if (unseen.isNotEmpty()) {
            // A programmatic text edit commits the composing text and moves the cursor past the share.
            text.edit {
                unseen.forEach { snippet ->
                    if (asCharSequence().isBlank()) {
                        replace(0, length, "")
                    } else {
                        append("\n\n")
                    }
                    append(snippet.text)
                }
                selection = TextRange(length)
            }
            sharedThrough = unseen.last().seq
        }
        val current = text.text.toString()
        return if (unseen.isNotEmpty() || current != lastFieldText) {
            lastFieldText = current
            current
        } else {
            null
        }
    }

    fun clearAfterSend() {
        text.setTextAndPlaceCursorAtEnd("")
        lastFieldText = ""
    }
}

private const val MAX_LINES = 8
private const val MAX_SUGGESTIONS = 4

@Composable
@Suppress("LongParameterList") // composer state plus the three pieces of screen state it shows
fun Composer(
    composer: ComposerState,
    canSend: Boolean,
    suggestions: Suggestions,
    labels: ComposerLabels,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (suggestions.labels.isNotEmpty()) SuggestionList(suggestions, composer.text::pickSuggestion)
            PickedLabelRow(labels, composer.enabled)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicTextField(
                    state = composer.text,
                    enabled = composer.enabled,
                    modifier = Modifier.weight(1f).focusRequester(composer.focusRequester),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = MAX_LINES),
                    decorator = { inner ->
                        Box(
                            Modifier
                                .background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            if (composer.text.text.isEmpty()) {
                                Text(
                                    "新しいアイデア",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            inner()
                        }
                    },
                )
                IconButton(
                    onClick = onSend,
                    enabled = canSend,
                    modifier = Modifier.size(44.dp),
                    colors =
                        IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.background,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                ) {
                    Icon(painterResource(R.drawable.ic_send), contentDescription = "送信")
                }
            }
            Text(
                "下書きは自動で保存されます",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val CHIP_HEIGHT = 32.dp
private val TOUCH = 48.dp

// The 48dp remove target is wider than the 24dp control drawn in it; the pill stops short of its edge.
private val REMOVE_TARGET_OVERHANG = 12.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickedLabelRow(
    labels: ComposerLabels,
    enabled: Boolean,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        // The visible pill is 32dp; the clickable box around it keeps the 48dp touch target.
        Box(
            Modifier.heightIn(min = TOUCH).clickable(enabled = enabled, role = Role.Button, onClick = labels.onOpen),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .height(CHIP_HEIGHT)
                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), CircleShape)
                    .padding(start = 10.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(painterResource(R.drawable.ic_label), contentDescription = null, modifier = Modifier.size(16.dp))
                Text("ラベル", style = MaterialTheme.typography.labelLarge)
            }
        }
        labels.picked.forEach { item ->
            val name =
                when (item) {
                    is PickedLabel.Existing -> labels.names.byId[item.id]
                    is PickedLabel.New -> item.name
                } ?: return@forEach
            PickedChip(name, enabled) { labels.onRemove(item) }
        }
    }
}

@Composable
private fun PickedChip(
    name: String,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    // Fixed 48dp outer height (the touch target): the 32dp pill is drawn inside it, and it can never grow.
    Box(Modifier.height(TOUCH)) {
        Box(
            Modifier
                .matchParentSize()
                .padding(vertical = (TOUCH - CHIP_HEIGHT) / 2)
                .padding(end = REMOVE_TARGET_OVERHANG)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
        )
        Row(Modifier.height(TOUCH), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "#$name",
                Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            IconButton(onClick = onRemove, enabled = enabled, modifier = Modifier.size(TOUCH)) {
                Icon(
                    painterResource(R.drawable.ic_close),
                    contentDescription = "${name}を外す",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
private fun SuggestionList(
    suggestions: Suggestions,
    onPick: (Label) -> Unit,
) {
    Column {
        Text(
            "ラベル候補 · よく使う順",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        suggestions.labels.take(MAX_SUGGESTIONS).forEach { label ->
            Row(
                Modifier.fillMaxWidth().clickable { onPick(label) }.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("#${label.name}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${suggestions.usage[label.id] ?: 0}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FutabaMono),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Replaces the trailing `#prefix` with the chosen label. */
private fun TextFieldState.pickSuggestion(label: Label) {
    edit {
        val hash = asCharSequence().lastIndexOfAny(charArrayOf('#', '＃'))
        if (hash >= 0) replace(hash, length, "#${label.name} ")
    }
}
