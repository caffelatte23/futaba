package io.github.caffelatte23.futaba.feature.trash

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import io.github.caffelatte23.futaba.core.data.AuthRepository
import io.github.caffelatte23.futaba.core.model.Note
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

class TrashDeletion
    @Inject
    constructor(
        private val db: FirebaseFirestore,
        private val auth: AuthRepository,
    ) {
        @Suppress("RedundantSuspendModifier") // Firestore Task.await suspends.
        suspend fun delete(notes: List<Note>) {
            val uid = checkNotNull(auth.uid.value)
            val collection = db.collection("users").document(uid).collection("notes")
            val cached =
                collection
                    .get(Source.CACHE)
                    .await()
                    .documents
                    .associateBy { it.id }
            // A pending local restore can be newer than the server's copy.
            val candidates =
                notes.filter { note ->
                    note.deletedAt != null && cached[note.id]?.getTimestamp("deletedAt")?.toInstant() == note.deletedAt
                }
            for (batch in candidates.chunked(TRANSACTION_BATCH_SIZE)) {
                check(auth.uid.value == uid)
                db
                    .runTransaction { transaction ->
                        val refs =
                            batch.mapNotNull { note ->
                                val ref = collection.document(note.id)
                                ref.takeIf {
                                    transaction.get(it).getTimestamp("deletedAt")?.toInstant() ==
                                        note.deletedAt
                                }
                            }
                        check(auth.uid.value == uid)
                        refs.forEach { transaction.delete(it) }
                    }.await()
            }
        }

        private companion object {
            const val TRANSACTION_BATCH_SIZE = 100
        }
    }
