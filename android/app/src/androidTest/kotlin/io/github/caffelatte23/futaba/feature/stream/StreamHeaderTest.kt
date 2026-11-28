package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.caffelatte23.futaba.core.designsystem.FutabaTheme
import io.github.caffelatte23.futaba.core.model.NoteFilter
import org.junit.Rule
import org.junit.Test

class StreamHeaderTest {
    @get:Rule val compose = createComposeRule()

    private fun showHeader(filter: NoteFilter) {
        compose.setContent {
            FutabaTheme {
                TopBar(filter, LabelNames(mapOf("a" to "仕事")), count = 3, onMenu = {}, onSearch = {})
            }
        }
    }

    @Test
    fun streamHeaderShowsLogo() {
        showHeader(NoteFilter.All)

        compose.onNodeWithText("Futaba").assertIsDisplayed()
    }

    @Test
    fun labelHeaderKeepsLabelName() {
        showHeader(NoteFilter.ByLabel("a"))

        compose.onNodeWithText("仕事").assertIsDisplayed()
        compose.onNodeWithText("Futaba").assertDoesNotExist()
    }

    @Test
    fun composerHintHasNoEnterWording() {
        compose.setContent {
            FutabaTheme {
                Composer(
                    ComposerState(
                        "",
                        enabled = true,
                    ),
                    canSend = false,
                    suggestions = Suggestions(emptyList(), emptyMap()),
                    onSend = {
                    },
                )
            }
        }

        compose.onNodeWithText("下書きは自動で保存されます").assertIsDisplayed()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasText("Enter", substring = true),
            ).assertDoesNotExist()
    }
}
