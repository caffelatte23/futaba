package io.github.caffelatte23.futaba.feature.labels

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.designsystem.FutabaTheme
import io.github.caffelatte23.futaba.core.model.Label
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test

class LabelSheetTest {
    @get:Rule val compose = createComposeRule()

    private val labels = List(8) { Label("l$it", "ラベル$it", "", it) }

    /** Header top once it stops moving (sheet entry and IME animations run outside the test clock). */
    private fun settledTop(): Dp {
        var last = Dp.Unspecified
        repeat(50) {
            compose.waitForIdle()
            val top = compose.onNodeWithText("ラベルを付ける").getUnclippedBoundsInRoot().top
            if (top == last) return top
            last = top
            Thread.sleep(200)
        }
        return last
    }

    @Test
    fun typingDoesNotMoveTheSheet() {
        val session = LabelSheetSession(CoroutineScope(Dispatchers.Main), { "new" }, { emptyMap() }, { _, _ -> })
        session.open()
        compose.setContent {
            FutabaTheme {
                val ui by session.state.collectAsState()
                ui?.let { LabelSheet(LabelSheetContent(emptyList(), labels), it, session) }
            }
        }
        // Focus first so the keyboard is already up; only the row count changes afterwards.
        compose.onNode(hasSetTextAction()).performClick()
        val before = settledTop()

        // Eight rows -> one match plus the 作成 row -> no match plus the 作成 row.
        compose.onNode(hasSetTextAction()).performTextInput("ラベル1")
        assertThat(settledTop()).isEqualTo(before)
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        assertThat(settledTop()).isEqualTo(before)
    }
}
