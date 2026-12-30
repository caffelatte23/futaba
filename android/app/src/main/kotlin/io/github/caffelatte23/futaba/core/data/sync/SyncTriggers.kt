package io.github.caffelatte23.futaba.core.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

private const val WRITE_DEBOUNCE_MS = 1_000L

/**
 * When to sync: a write (after [WRITE_DEBOUNCE_MS] of quiet, so a burst sends once), the app coming to the
 * foreground, the network coming back (not the first reading), and leaving the foreground with an unsent outbox
 * ([scheduleWork], which
 * runs once when a network is available). There is no timer: without one of these nothing is requested.
 * [request] only asks; the engine collapses overlapping requests.
 */
@Suppress("LongParameterList") // seven distinct inputs; a holder type would only add indirection
class SyncTriggers(
    private val scope: CoroutineScope,
    private val writes: Flow<Unit>,
    private val foreground: Flow<Boolean>,
    private val online: Flow<Boolean>,
    private val hasPending: suspend () -> Boolean,
    private val request: () -> Unit,
    private val scheduleWork: () -> Unit,
) {
    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch { writes.debounce(WRITE_DEBOUNCE_MS).collect { request() } }
        scope.launch {
            online
                .distinctUntilChanged()
                .drop(1)
                .filter { it }
                .collect { request() }
        }
        scope.launch {
            var wasForeground = false // starting in the background is not leaving
            foreground.distinctUntilChanged().collect { visible ->
                if (visible) {
                    request()
                } else if (wasForeground && hasPending()) {
                    scheduleWork()
                }
                wasForeground = visible
            }
        }
    }
}
