package io.github.caffelatte23.futaba.core.data

import io.github.caffelatte23.futaba.core.model.PickedLabel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class DraftIntent(
    val text: String,
    val picked: List<PickedLabel>,
    val pickedOwner: String?,
    val seq: Long,
)

data class SharedSnippet(
    val seq: Long,
    val text: String,
)

/** Tracks the newest draft intent in memory and orders writes across ViewModels. */
@Singleton
class DraftStore
    @Inject
    constructor(
        private val prefs: UserPreferencesRepository,
    ) {
        private val seq = AtomicLong()
        private val intent = MutableStateFlow<DraftIntent?>(null)
        private val unconsumedShares = MutableStateFlow<List<SharedSnippet>>(emptyList())
        private val lock = Mutex()
        private var lastWritten = 0L

        val latestIntent = intent.asStateFlow()
        val sharedSnippets = unconsumedShares.asStateFlow()

        fun consumeSharedSnippets(through: Long) {
            unconsumedShares.update { snippets -> snippets.dropWhile { it.seq <= through } }
        }

        fun nextSeq(): Long = seq.incrementAndGet()

        fun registerIntent(
            text: String,
            picked: List<PickedLabel> = emptyList(),
            owner: String? = null,
        ): DraftIntent {
            val registered = DraftIntent(text, picked, owner, nextSeq())
            intent.update { current ->
                if (current == null || registered.seq > current.seq) registered else current
            }
            return registered
        }

        @Suppress("RedundantSuspendModifier") // Flow.first and withContext suspend.
        suspend fun append(text: String) =
            lock.withLock {
                val saved = intent.value?.text ?: prefs.draft.first()
                val savedPicked = intent.value?.picked ?: prefs.draftPicked.first()
                val savedOwner = intent.value?.pickedOwner ?: prefs.draftPickedOwner.first()
                withContext(NonCancellable) {
                    val appended =
                        checkNotNull(
                            intent.updateAndGet { current ->
                                val draft = current?.text ?: saved
                                val combined = if (draft.isBlank()) text else "$draft\n\n$text"
                                DraftIntent(
                                    combined,
                                    current?.picked ?: savedPicked,
                                    current?.pickedOwner ?: savedOwner,
                                    nextSeq(),
                                )
                            },
                        )
                    // Retain each payload even when the flow conflates successive appends.
                    unconsumedShares.update { it + SharedSnippet(appended.seq, text) }
                    persist(appended.text, appended.picked, appended.pickedOwner, appended.seq)
                }
            }

        suspend fun write(
            text: String,
            seq: Long,
            picked: List<PickedLabel> = emptyList(),
            owner: String? = null,
        ) = lock.withLock {
            if (seq > lastWritten) {
                // Once a write starts, cancellation must not leave disk ahead of lastWritten.
                withContext(NonCancellable) {
                    persist(text, picked, owner, seq)
                }
            }
        }

        private suspend fun persist(
            text: String,
            picked: List<PickedLabel>,
            owner: String?,
            seq: Long,
        ) {
            prefs.setDraft(text, picked, owner)
            lastWritten = seq
        }
    }
