package io.github.caffelatte23.futaba.feature.labels

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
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
        compose.waitForIdle()
        val before = compose.onNodeWithText("ラベルを付ける").getUnclippedBoundsInRoot().top

        // Many rows -> only the 作成 row: the row count changes on every step.
        compose.onNode(hasSetTextAction()).performTextInput("ラベル1")
        compose.waitForIdle()
        assertThat(compose.onNodeWithText("ラベルを付ける").getUnclippedBoundsInRoot().top).isEqualTo(before)
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        compose.waitForIdle()
        assertThat(compose.onNodeWithText("ラベルを付ける").getUnclippedBoundsInRoot().top).isEqualTo(before)
    }
}
