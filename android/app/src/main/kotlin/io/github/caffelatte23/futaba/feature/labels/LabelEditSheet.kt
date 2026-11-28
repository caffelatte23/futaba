package io.github.caffelatte23.futaba.feature.labels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.designsystem.LabelPalette

/** Edit sheet for one label, or an empty one for a new label ([LabelSheetState.id] is null). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelEditSheet(
    state: LabelSheetState,
    actions: LabelSheetActions,
    modifier: Modifier = Modifier,
) {
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || actions.canDismiss() },
        )
    val isNew = state.id == null
    ModalBottomSheet(onDismissRequest = actions.dismiss, sheetState = sheetState, modifier = modifier) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(if (isNew) R.string.label_sheet_add_title else R.string.label_sheet_edit_title),
                style = MaterialTheme.typography.titleLarge,
            )
            SheetNameField(state, actions)
            ColorChoices(state.color, state.saving, actions.changeColor)
            Text(
                stringResource(R.string.label_sheet_note),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!isNew) {
                    TextButton(onClick = actions.delete, enabled = !state.saving) {
                        Text(stringResource(R.string.label_sheet_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                Box(Modifier.weight(1f))
                TextButton(onClick = actions.dismiss, enabled = !state.saving) {
                    Text(stringResource(R.string.label_sheet_cancel))
                }
                TextButton(onClick = actions.save, enabled = !state.saving) {
                    Text(stringResource(R.string.label_sheet_save))
                }
            }
        }
    }
}

@Composable
private fun SheetNameField(
    state: LabelSheetState,
    actions: LabelSheetActions,
) {
    val error =
        when (state.error) {
            LabelEditError.Blank -> R.string.label_name_blank
            LabelEditError.Duplicate -> R.string.label_name_duplicate
            LabelEditError.SaveFailed -> R.string.label_save_failed
            null -> null
        }
    OutlinedTextField(
        value = state.name,
        onValueChange = actions.changeName,
        modifier = Modifier.fillMaxWidth(),
        readOnly = state.saving,
        label = { Text(stringResource(R.string.label_sheet_name)) },
        isError = error != null,
        supportingText = error?.let { { Text(stringResource(it)) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.save() }),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorChoices(
    selected: String,
    saving: Boolean,
    onColor: (String) -> Unit,
) {
    val current = LabelPalette.entries.firstOrNull { it.stored.equals(selected, ignoreCase = true) }
    // Wraps on narrow widths (six 48dp targets need 288dp) instead of clipping the last swatch.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        LabelPalette.entries.forEach { choice ->
            val title = stringResource(choice.title)
            val description = stringResource(R.string.label_color, title)
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(enabled = !saving, role = Role.RadioButton) { onColor(choice.stored) }
                    .semantics {
                        contentDescription = description
                        this.selected = choice == current
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .background(choice.swatch ?: MaterialTheme.colorScheme.onSurfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (choice == current) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.surface,
                        )
                    }
                }
            }
        }
    }
}

class LabelSheetActions(
    val changeName: (String) -> Unit,
    val changeColor: (String) -> Unit,
    val save: () -> Unit,
    val delete: () -> Unit,
    val dismiss: () -> Unit,
    val canDismiss: () -> Boolean,
)
