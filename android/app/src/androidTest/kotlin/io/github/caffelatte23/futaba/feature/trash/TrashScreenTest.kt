package io.github.caffelatte23.futaba.feature.trash

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.designsystem.FutabaTheme
import io.github.caffelatte23.futaba.core.model.Note
import org.junit.Rule
import org.junit.Test
import java.time.Duration
import java.time.Instant

class TrashScreenTest {
    @get:Rule val compose = createComposeRule()

    private val now = Instant.parse("2026-11-28T12:00:00Z")
    private val note = Note("id", "あいうえおかきくけこさし", emptyList(), false, now, now, now.minus(Duration.ofDays(7)))

    @Test
    fun rowHasRestoreAndDeleteIconButtons() {
        val restored = mutableListOf<Note>()
        val deleted = mutableListOf<List<Note>>()
        showTrash(onRestore = { restored.add(it) }, onDelete = { deleted.add(it) })

        compose.onNodeWithContentDescription("『あいうえおかきくけこ』を元に戻す").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("『あいうえおかきくけこ』を完全に削除").assertHasClickAction().performClick()

        compose.runOnIdle {
            assertThat(restored).containsExactly(note)
            assertThat(deleted).containsExactly(listOf(note))
        }
    }

    @Test
    fun rowShowsDaysLeft() {
        showTrash()

        compose.onNodeWithText("あと23日で消去").assertIsDisplayed()
    }

    @Test
    fun deleteAllIsInTopBar() {
        val deleted = mutableListOf<List<Note>>()
        val otherNote = note.copy(id = "other", text = "別のメモ")
        showTrash(notes = listOf(note, otherNote), onDelete = { deleted.add(it) })

        compose
            .onNode(hasContentDescription("すべて完全に削除") and hasAnyAncestor(hasTestTag("trashTopBar")))
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertThat(deleted).containsExactly(listOf(note, otherNote)) }
    }

    private fun showTrash(
        notes: List<Note> = listOf(note),
        onRestore: (Note) -> Unit = {},
        onDelete: (List<Note>) -> Unit = {},
    ) {
        compose.setContent {
            FutabaTheme {
                TrashContent(
                    state = TrashContentState(notes, now),
                    onBack = {},
                    onRestore = onRestore,
                    onDelete = onDelete,
                    emptyContent = {},
                )
            }
        }
    }
}
