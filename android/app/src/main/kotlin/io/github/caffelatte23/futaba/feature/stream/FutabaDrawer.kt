package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.designsystem.FutabaLogo
import io.github.caffelatte23.futaba.core.model.Label
import io.github.caffelatte23.futaba.core.model.NoteFilter

/** Drawer content: the highlighted filter and the label rows; wrapped so Compose can skip recomposition. */
@Immutable
data class DrawerContent(
    val current: NoteFilter,
    val labels: List<DrawerLabel>,
)

data class DrawerLabel(
    val label: Label,
    val count: Int,
)

/** Labels in their `order`, each with its live-note count (0 when unused). */
fun drawerLabels(
    labels: List<Label>,
    usage: Map<String, Int>,
): List<DrawerLabel> = labels.sortedBy(Label::order).map { DrawerLabel(it, usage[it.id] ?: 0) }

@Suppress("LongParameterList") // One callback per drawer destination.
@Composable
fun FutabaDrawer(
    content: DrawerContent,
    onSelect: (NoteFilter) -> Unit,
    onManageLabels: () -> Unit,
    onAddLabel: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = content.current
    ModalDrawerSheet(modifier, drawerContainerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            FutabaLogo(Modifier.padding(24.dp))
            DrawerRow("すべて", current == NoteFilter.All) { onSelect(NoteFilter.All) }
            DrawerRow("ピン留め", current == NoteFilter.Pinned) { onSelect(NoteFilter.Pinned) }
            DrawerRow("ラベルなし", current == NoteFilter.Unlabeled) { onSelect(NoteFilter.Unlabeled) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(
                Modifier.padding(start = 28.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "ラベル",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = onAddLabel) {
                    Icon(
                        painterResource(R.drawable.ic_add),
                        stringResource(R.string.label_add_button),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content.labels.forEach { (label, count) ->
                DrawerRow("${label.name}  $count", current == NoteFilter.ByLabel(label.id)) {
                    onSelect(NoteFilter.ByLabel(label.id))
                }
            }
            DrawerRow("＋ 新しいラベル", false, onAddLabel)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            DrawerRow("ラベルの管理", false, onManageLabels)
            DrawerRow("設定", false, onSettings)
        }
    }
}

@Composable
private fun DrawerRow(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    NavigationDrawerItem(
        label = { Text(text) },
        selected = selected,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp),
        colors =
            NavigationDrawerItemDefaults.colors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedTextColor = MaterialTheme.colorScheme.onPrimary,
                unselectedTextColor = MaterialTheme.colorScheme.onSurface,
            ),
    )
}
