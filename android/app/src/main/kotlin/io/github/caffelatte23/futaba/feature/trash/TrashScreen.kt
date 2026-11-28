package io.github.caffelatte23.futaba.feature.trash

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.model.Note
import java.time.Duration
import java.time.Instant

private const val TRASH_DAYS = 30L
private const val NOTE_PREVIEW_LENGTH = 10

internal fun trashDaysLeft(
    deletedAt: Instant,
    now: Instant,
): Int = (TRASH_DAYS - Duration.between(deletedAt, now).toDays()).coerceIn(0L, TRASH_DAYS).toInt()

internal fun trashNotePreview(text: String): String =
    text.substring(0, text.offsetByCodePoints(0, minOf(text.codePointCount(0, text.length), NOTE_PREVIEW_LENGTH)))

@Immutable
internal data class TrashContentState(
    val notes: List<Note>,
    val now: Instant,
    val deleting: Boolean = false,
    val deleteFailed: Boolean = false,
)

@Composable
fun TrashScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TrashViewModel = hiltViewModel(),
    emptyContent: @Composable () -> Unit,
) {
    val notes by viewModel.notes.collectAsStateWithLifecycle()
    val deleting by viewModel.deleting.collectAsStateWithLifecycle()
    val deleteFailed by viewModel.deleteFailed.collectAsStateWithLifecycle()
    TrashContent(
        state = TrashContentState(notes, Instant.now(), deleting, deleteFailed),
        onBack = onBack,
        onRestore = viewModel::restore,
        onDelete = viewModel::deleteForever,
        modifier = modifier,
        emptyContent = emptyContent,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList") // Navigation, row actions and the shared empty state have separate callbacks.
@Composable
internal fun TrashContent(
    state: TrashContentState,
    onBack: () -> Unit,
    onRestore: (Note) -> Unit,
    onDelete: (List<Note>) -> Unit,
    modifier: Modifier = Modifier,
    emptyContent: @Composable () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val deleteFailedMessage = stringResource(R.string.trash_delete_failed)
    LaunchedEffect(state.deleteFailed, deleteFailedMessage) {
        if (state.deleteFailed) snackbar.showSnackbar(deleteFailedMessage)
    }
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_trash), fontWeight = FontWeight.Bold) },
                modifier = Modifier.testTag("trashTopBar"),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.settings_back))
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onDelete(state.notes) },
                        enabled = state.notes.isNotEmpty() && !state.deleting,
                        colors =
                            IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                    ) {
                        Icon(painterResource(R.drawable.ic_label_delete), stringResource(R.string.trash_delete_all))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.notes.isEmpty()) {
                item { emptyContent() }
            } else {
                item { TrashLegend() }
            }
            items(state.notes, key = { it.id }) { note ->
                TrashRow(note, state.now, Modifier.clip(RoundedCornerShape(16.dp))) {
                    TrashRowActions(
                        preview = trashNotePreview(note.text),
                        enabled = !state.deleting,
                        onRestore = { onRestore(note) },
                        onDelete = { onDelete(listOf(note)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrashLegend(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_restore), null, Modifier.size(16.dp), tint = color)
        Text(stringResource(R.string.trash_restore_hint), color = color, style = MaterialTheme.typography.bodySmall)
        Icon(painterResource(R.drawable.ic_delete_forever), null, Modifier.size(16.dp), tint = color)
        Text(stringResource(R.string.trash_delete_hint), color = color, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun TrashRow(
    note: Note,
    now: Instant,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
) {
    ListItem(
        headlineContent = { Text(note.text, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        modifier = modifier,
        supportingContent = {
            note.deletedAt?.let {
                Text(
                    stringResource(R.string.trash_days_left, trashDaysLeft(it, now)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingContent = actions,
    )
}

@Composable
private fun TrashRowActions(
    preview: String,
    enabled: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier) {
        IconButton(
            onClick = onRestore,
            enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) {
            Icon(painterResource(R.drawable.ic_restore), stringResource(R.string.trash_restore, preview))
        }
        IconButton(
            onClick = onDelete,
            enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        ) {
            Icon(painterResource(R.drawable.ic_delete_forever), stringResource(R.string.trash_delete_forever, preview))
        }
    }
}
