package io.github.caffelatte23.futaba.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.caffelatte23.futaba.feature.detail.DetailScreen
import io.github.caffelatte23.futaba.feature.search.SearchScreen
import io.github.caffelatte23.futaba.feature.stream.StreamScreen

private const val SLIDE_MS = 300
private const val PARALLAX_DIVISOR = 4

// Horizontal slide; the screen underneath moves a quarter as far.
private val FORWARD =
    slideInHorizontally(tween(SLIDE_MS)) { width -> width } togetherWith
        slideOutHorizontally(tween(SLIDE_MS)) { width -> -width / PARALLAX_DIVISOR }
private val BACK =
    slideInHorizontally(tween(SLIDE_MS)) { width -> -width / PARALLAX_DIVISOR } togetherWith
        slideOutHorizontally(tween(SLIDE_MS)) { width -> width }

@Composable
fun FutabaNavDisplay(modifier: Modifier = Modifier) {
    val backStack = rememberNavBackStack(Stream())
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        onBack = { backStack.removeLastOrNull() },
        transitionSpec = { FORWARD },
        popTransitionSpec = { BACK },
        predictivePopTransitionSpec = { BACK },
        entryDecorators =
            listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
            ),
        entryProvider =
            entryProvider {
                entry<Stream> { key ->
                    StreamScreen(
                        filter = key.filter,
                        // A filter switch replaces the top Stream instead of stacking another one.
                        onNavigate = { target ->
                            when {
                                target !is Stream -> backStack.add(target)

                                // Only the visible (top) Stream may replace itself; an outgoing one must not.
                                backStack.lastOrNull() == key -> backStack[backStack.lastIndex] = target
                            }
                        },
                    )
                }
                // Placeholders: Tasks 8-13 replace these with real screens.
                entry<Detail> { key -> DetailScreen(key.noteId, onBack = { backStack.removeLastOrNull() }) }
                entry<Search> {
                    SearchScreen(
                        onBack = { backStack.removeLastOrNull() },
                        onOpenNote = { noteId -> backStack.add(Detail(noteId)) },
                    )
                }
                entry<Settings> {
                    io.github.caffelatte23.futaba.feature.settings.SettingsScreen(
                        onBack = { backStack.removeLastOrNull() },
                        onTrash = { backStack.add(Trash) },
                    )
                }
                entry<LabelEdit> { key ->
                    io.github.caffelatte23.futaba.feature.labels.LabelEditScreen(
                        openNew = key.openNew,
                        onBack = { backStack.removeLastOrNull() },
                    )
                }
                entry<Trash> {
                    io.github.caffelatte23.futaba.feature.trash.TrashScreen(onBack = { backStack.removeLastOrNull() }) {
                        Placeholder(
                            androidx.compose.ui.res
                                .stringResource(io.github.caffelatte23.futaba.R.string.trash_empty),
                        )
                    }
                }
            },
    )
}

@Composable
private fun Placeholder(name: String) {
    Text(name)
}
