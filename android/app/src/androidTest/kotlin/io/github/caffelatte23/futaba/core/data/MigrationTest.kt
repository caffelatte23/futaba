package io.github.caffelatte23.futaba.core.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.data.local.FutabaDatabase
import io.github.caffelatte23.futaba.core.data.local.MIGRATION_1_2
import org.junit.Rule
import org.junit.Test

private const val DB_NAME = "migration-test"

class MigrationTest {
    @get:Rule
    val helper =
        MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FutabaDatabase::class.java)

    private fun SupportSQLiteDatabase.rows(sql: String): List<List<Any?>> =
        query(sql).use { c ->
            generateSequence { if (c.moveToNext()) c else null }
                .map { cur ->
                    (0 until cur.columnCount).map {
                        when (cur.getType(it)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> null
                            android.database.Cursor.FIELD_TYPE_INTEGER -> cur.getLong(it)
                            else -> cur.getString(it)
                        }
                    }
                }.toList()
        }

    @Test
    fun migration1To2KeepsEveryRowAndNeverReusesASeq() {
        val notes = "SELECT * FROM notes ORDER BY uid, id"
        val labels = "SELECT * FROM labels ORDER BY uid, id"
        val state = "SELECT * FROM sync_state ORDER BY uid"
        val outbox = "SELECT seq, uid, noteId, payload FROM outbox ORDER BY seq"
        val v1 = helper.createDatabase(DB_NAME, 1)
        v1.execSQL("INSERT INTO notes VALUES ('u1','n1','hello',1,10,20,NULL,'https://x.test','t','[\"l1\"]')")
        v1.execSQL("INSERT INTO notes VALUES ('u2','n2','other',0,11,21,30,NULL,NULL,'[]')")
        v1.execSQL("INSERT INTO labels VALUES ('u1','l1','idea','#fff',0)")
        v1.execSQL("INSERT INTO sync_state VALUES ('u1','device-1',7,'epoch-1')")
        v1.execSQL("INSERT INTO sync_state VALUES ('u2','device-2',NULL,NULL)")
        for (i in 1..3) {
            v1.execSQL("INSERT INTO outbox (uid, noteId, payload) VALUES ('u1', 'n1', '{\"p\":$i}')")
        }
        v1.execSQL("DELETE FROM outbox WHERE seq = 3") // the highest seq is gone, but must stay used
        val before = listOf(notes, labels, state, outbox).map { v1.rows(it) }
        v1.close()

        val v2 = helper.runMigrationsAndValidate(DB_NAME, 2, true, MIGRATION_1_2)
        assertThat(listOf(notes, labels, state, outbox).map { v2.rows(it) }).isEqualTo(before)
        assertThat(v2.rows("SELECT seq, rejected FROM outbox ORDER BY seq"))
            .containsExactly(listOf(1L, 0L), listOf(2L, 0L))
            .inOrder()
        v2.execSQL("INSERT INTO outbox (uid, noteId, payload) VALUES ('u1', 'n1', '{\"p\":4}')")
        assertThat(v2.rows("SELECT seq, rejected FROM outbox WHERE seq > 2")).containsExactly(listOf(4L, 0L))
        v2.close()
    }
}
