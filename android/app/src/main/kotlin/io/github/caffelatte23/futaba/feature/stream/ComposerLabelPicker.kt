package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.designsystem.LabelPalette
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.PickedLabel

private const val MAX_ROWS = 6
private val SEARCH_HEIGHT = 48.dp

/** Labels to show for [query]: usage order when empty, otherwise the name matches. */
internal fun pickerLabels(
    labels: List<Label>,
    usage: Map<String, Int>,
    query: String,
): List<Label> {
    val q = query.trim()
    return labels
        .filter { it.name.contains(q, ignoreCase = true) }
        .sortedWith(compareByDescending<Label> { usage[it.id] ?: 0 }.thenBy(Label::order))
}

/** The name to offer 「新しいラベルにする」 for: typed text that matches no label or picked new name. */
internal fun newPickableName(
    query: String,
    labels: List<Label>,
    picked: List<PickedLabel>,
): String? =
    query.trim().replace(Regex("\\s+"), " ").takeIf { q ->
        q.isNotEmpty() &&
            labels.none { it.name.equals(q, ignoreCase = true) } &&
            picked.none { it is PickedLabel.New && it.name.equals(q, ignoreCase = true) }
    }

/** What the picker shows; wrapped so Compose can skip recomposition. */
@Immutable
data class PickerChoices(
    val labels: List<Label>,
    val usage: Map<String, Int>,
    val picked: List<PickedLabel>,
)

/** Picks labels for the note being typed. Toggles apply at once; 完了, swipe and Back just close. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposerLabelPicker(
    choices: PickerChoices,
    onToggle: (PickedLabel) -> Unit,
    onDismiss: () -> Unit,
) {
    val (labels, usage, picked) = choices
    var query by rememberSaveable { mutableStateOf("") }
    // The list area keeps the height of the rows shown when the field is empty, so typing never moves the sheet.
    val listHeight = remember { ROW_HEIGHT * labels.size.coerceIn(1, MAX_ROWS) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.navigationBarsPadding().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.padding(start = 24.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("ラベル", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onDismiss) { Text("完了") }
            }
            SearchField(query, { query = it.replace("\n", " ") })
            LazyColumn(Modifier.height(listHeight)) {
                newPickableName(query, labels, picked)?.let { name ->
                    item(key = "new") {
                        NewLabelRow(name) {
                            onToggle(PickedLabel.New(name))
                            query = ""
                        }
                    }
                }
                items(
                    picked.filterIsInstance<PickedLabel.New>().filter { it.name.contains(query.trim(), true) },
                    key = { "new-${it.name}" },
                ) { new ->
                    LabelRow(new.name, null, checked = true) { onToggle(new) }
                }
                items(pickerLabels(labels, usage, query), key = { it.id }) { label ->
                    val existing = PickedLabel.Existing(label.id)
                    LabelRow(label.name, label.color, existing in picked) { onToggle(existing) }
                }
            }
            Text(
                "探す欄が空のときは、よく使う順に全ラベルを表示。新しいラベルは送信したときに作られます",
                Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    onChange: (String) -> Unit,
) {
    BasicTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(SEARCH_HEIGHT),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
        singleLine = true,
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        MaterialTheme.colorScheme.background,
                        CircleShape,
                    ).padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        "ラベルを探す・作る",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                inner()
            }
        },
    )
}

@Composable
private fun NewLabelRow(
    name: String,
    onCreate: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .toggleable(value = false, role = Role.Button, onValueChange = { onCreate() })
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(14.dp))
        Text("「$name」を新しいラベルにする", style = MaterialTheme.typography.bodyLarge)
    }
}

private val ROW_HEIGHT = 52.dp

@Composable
private fun LabelRow(
    name: String,
    color: String?,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val dot =
        LabelPalette.entries.firstOrNull { it.stored.equals(color, ignoreCase = true) }?.swatch
            ?: MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.padding(horizontal = 4.dp).size(12.dp).dot(dot))
        Text(name, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.bodyLarge)
        Checkbox(checked = checked, onCheckedChange = null)
    }
}

private fun Modifier.dot(color: Color) = background(color, CircleShape)
