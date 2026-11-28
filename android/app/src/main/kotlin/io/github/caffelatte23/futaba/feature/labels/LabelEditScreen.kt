package io.github.caffelatte23.futaba.feature.labels

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.caffelatte23.futaba.R
import io.github.caffelatte23.futaba.core.designsystem.LabelPalette
import io.github.caffelatte23.futaba.core.model.Label

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelEditScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    openNew: Boolean = false,
    viewModel: LabelEditViewModel = hiltViewModel(),
) {
    val content by viewModel.content.collectAsStateWithLifecycle()
    val sheet by viewModel.sheet.collectAsStateWithLifecycle()
    val undo by viewModel.pendingUndo.collectAsStateWithLifecycle()
    val failed by viewModel.operationFailed.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openNew) {
        if (openNew && !opened) viewModel.openNew()
        opened = true
    }
    LabelEditSnackbar(undo, failed, snackbar, viewModel::undoDelete, viewModel::clearOperationError)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.label_edit_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.settings_back))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = viewModel::openNew,
                icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                text = { Text(stringResource(R.string.label_add_button)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LabelList(
            content = content,
            onOpen = viewModel::openEdit,
            onReorder = viewModel::reorder,
            modifier = Modifier.padding(padding),
        )
    }
    sheet?.let {
        LabelEditSheet(
            state = it,
            actions =
                LabelSheetActions(
                    viewModel::changeSheetName,
                    viewModel::changeSheetColor,
                    viewModel::saveSheet,
                    viewModel::deleteFromSheet,
                    viewModel::dismissSheet,
                    viewModel::canDismissSheet,
                ),
        )
    }
}

@Composable
private fun LabelEditSnackbar(
    undo: PendingLabelUndo?,
    failed: Boolean,
    snackbar: SnackbarHostState,
    onUndo: (PendingLabelUndo) -> Unit,
    onClearError: () -> Unit,
) {
    val deleted = stringResource(R.string.label_deleted)
    val action = stringResource(R.string.label_undo)
    val failure = stringResource(R.string.label_operation_failed)
    val performUndo by rememberUpdatedState(onUndo)
    val clearError by rememberUpdatedState(onClearError)
    LaunchedEffect(undo, failed, deleted, action, failure) {
        val offer = undo
        if (offer != null) {
            val result = snackbar.showSnackbar(deleted, action, duration = SnackbarDuration.Indefinite)
            if (result == SnackbarResult.ActionPerformed) performUndo(offer)
        } else if (failed) {
            snackbar.showSnackbar(failure)
            clearError()
        }
    }
}

@Composable
private fun LabelList(
    content: LabelEditContent,
    onOpen: (Label) -> Unit,
    onReorder: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val drag = remember { LabelReorderState() }
    val sourceOrder = remember(content.labels) { content.labels.map(Label::id) }
    val latestOrder = rememberUpdatedState(sourceOrder)
    val reorder = rememberUpdatedState(onReorder)
    val labelsById = remember(content.labels) { content.labels.associateBy(Label::id) }
    val order = drag.ids ?: sourceOrder
    val labels = remember(order, labelsById) { order.mapNotNull(labelsById::get) }
    ScrollWhileDragging(drag, listState)
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        // Bottom room keeps the last row clear of the extended button.
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(labels, key = { _, label -> label.id }) { index, label ->
            val up = stringResource(R.string.label_move_up)
            val down = stringResource(R.string.label_move_down)
            val moveActions = moveActions(index, order, up, down, onReorder)
            LabelRow(
                label = label,
                count = content.usage[label.id] ?: 0,
                onClick = { onOpen(label) },
                modifier = Modifier.fillMaxWidth().offsetDraggedRow(label.id, drag, listState),
            ) {
                Box(
                    Modifier
                        .reorderHandle(label.id, drag, listState, latestOrder, reorder)
                        .semantics { customActions = moveActions }
                        .size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_label_drag),
                        stringResource(R.string.label_drag, label.name),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            Text(
                stringResource(R.string.label_edit_hint),
                modifier = Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ScrollWhileDragging(
    drag: LabelReorderState,
    state: LazyListState,
) {
    val density = LocalDensity.current
    val edge = with(density) { 56.dp.toPx() }
    val maxStep = with(density) { 10.dp.toPx() }
    LaunchedEffect(drag.draggedId, drag, state, edge, maxStep) {
        while (drag.draggedId != null) {
            withFrameNanos { }
            val step = drag.edgeScroll(state.layoutInfo, edge, maxStep)
            if (step != 0f && state.scrollBy(step) != 0f) drag.move(0f, state.layoutInfo)
        }
    }
}

@Composable
private fun LabelRow(
    label: Label,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dragHandle: @Composable () -> Unit,
) {
    val selected =
        LabelPalette.entries.firstOrNull { it.stored.equals(label.color, ignoreCase = true) } ?: LabelPalette.Default
    Surface(onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.medium) {
        Row(
            modifier = Modifier.height(64.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(16.dp)
                    .background(selected.swatch ?: MaterialTheme.colorScheme.onSurfaceVariant, CircleShape),
            )
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(
                    label.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    stringResource(R.string.label_usage, count),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            dragHandle()
        }
    }
}
