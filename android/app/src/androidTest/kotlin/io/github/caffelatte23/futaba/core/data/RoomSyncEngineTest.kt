package io.github.caffelatte23.futaba.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.NoteEntity
import io.github.caffelatte23.futaba.core.data.local.pendingOps
import io.github.caffelatte23.futaba.core.data.sync.FutabaApi
import io.github.caffelatte23.futaba.core.data.sync.RoomSyncStore
import io.github.caffelatte23.futaba.core.data.sync.SyncEngine
import io.github.caffelatte23.futaba.core.data.sync.SyncNote
import io.github.caffelatte23.futaba.core.data.sync.SyncOp
import io.github.caffelatte23.futaba.core.data.sync.SyncRequest
import io.github.caffelatte23.futaba.core.data.sync.SyncResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

private const val TIMEOUT_MS = 15_000L

/** The engine against a real Room database: what unit tests with a fake store cannot show. */
class RoomSyncEngineTest {
    @Suppress("InjectDispatcher") // test scope; nothing to inject
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var db: FutabaDatabase
    private lateinit var repo: RoomNoteRepository
    private lateinit var engine: SyncEngine
    private val gate = CompletableDeferred<Unit>()
    private val requested = CompletableDeferred<Unit>()

    private val api =
        object : FutabaApi {
            override suspend fun signIn(idToken: String) = error("unused")

            override suspend fun signOut(token: String) = error("unused")

            override suspend fun sync(
                token: String,
                request: SyncRequest,
            ): SyncResponse {
                requested.complete(Unit)
                gate.await() // the server computed this page before the edit below
                return SyncResponse(
                    ackSeq = 0,
                    rejected = emptyList(),
                    epoch = "e",
                    rev = 5,
                    more = false,
                    notes = listOf(SyncNote("a", text = "server", createdAt = 1, updatedAt = 1)),
                    labels = emptyList(),
                )
            }
        }

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, FutabaDatabase::class.java).build()
        val prefs = context.getSharedPreferences("room-sync-engine-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val sessions = SessionStore(prefs).also { it.save(Session("u1", "a@example.com", "tok")) }
        repo = RoomNoteRepository(db, MutableStateFlow("u1"), {}, scope)
        engine = SyncEngine(api, sessions, RoomSyncStore(db), scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test
    fun anEditMadeWhileAPullIsInFlightSurvivesIt() =
        runBlocking {
            db.dao().upsertNotes(listOf(NoteEntity("u1", "a", "old", false, 1, 1, null, null, null, "[]")))
            val done = scope.async { engine.syncNow() }
            withTimeout(TIMEOUT_MS) { requested.await() }

            repo.updateText("a", "mine")
            withTimeout(TIMEOUT_MS) { repo.linkTarget("u1", "none") } // the queued write has run
            gate.complete(Unit)

            assertThat(withTimeout(TIMEOUT_MS) { done.await() }).isTrue()
            assertThat(
                db
                    .dao()
                    .notes("u1")
                    .single()
                    .text,
            ).isEqualTo("mine")
            assertThat(db.pendingOps("u1").single()).isInstanceOf(SyncOp.NotePatch::class.java)
        }
}
