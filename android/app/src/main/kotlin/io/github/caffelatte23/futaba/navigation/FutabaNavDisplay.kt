package io.github.caffelatte23.futaba.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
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
internal val FORWARD =
    slideInHorizontally(tween(SLIDE_MS)) { width -> width } togetherWith
        slideOutHorizontally(tween(SLIDE_MS)) { width -> -width / PARALLAX_DIVISOR }
private val BACK =
    slideInHorizontally(tween(SLIDE_MS)) { width -> -width / PARALLAX_DIVISOR } togetherWith
        slideOutHorizontally(tween(SLIDE_MS)) { width -> width }

// Screens such as Stream / Detail / Search have no background, so the slide would show the screen underneath.
@Composable
internal fun <T : Any> opaqueBackgroundNavEntryDecorator(): NavEntryDecorator<T> =
    NavEntryDecorator { entry ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { entry.Content() }
    }

// The NavDisplay settings (transitions, decorators) shared by the app and its test.
// NavDisplay itself takes a List; the stack is snapshot state.
@Composable
@Suppress("UnstableCollections")
internal fun <T : Any> FutabaNavHost(
    backStack: List<T>,
    onBack: () -> Unit,
    entryProvider: (T) -> NavEntry<T>,
    modifier: Modifier = Modifier,
) {
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        onBack = onBack,
        transitionSpec = { FORWARD },
        popTransitionSpec = { BACK },
        predictivePopTransitionSpec = { BACK },
        entryDecorators =
            listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
                opaqueBackgroundNavEntryDecorator(),
            ),
        entryProvider = entryProvider,
    )
}

@Composable
fun FutabaNavDisplay(
    modifier: Modifier = Modifier,
    requestedNoteId: String? = null,
    onConsumeNoteRequest: () -> Unit = {},
) {
    val backStack = rememberNavBackStack(Stream())
    val consumeNoteRequest by rememberUpdatedState(onConsumeNoteRequest)
    if (requestedNoteId != null) {
        LaunchedEffect(requestedNoteId) {
            val detail = Detail(requestedNoteId)
            val existing = backStack.lastIndexOf(detail)
            if (existing < 0) backStack.add(detail) else backStack.subList(existing + 1, backStack.size).clear()
            consumeNoteRequest()
        }
    }
    FutabaNavHost(
        backStack = backStack,
        modifier = modifier,
        onBack = { backStack.removeLastOrNull() },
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
