package io.github.caffelatte23.futaba.feature.stream

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.designsystem.FutabaColors
import io.github.caffelatte23.futaba.core.designsystem.FutabaTheme
import io.github.caffelatte23.futaba.core.designsystem.LocalLinkRowColors
import io.github.caffelatte23.futaba.core.domain.LinkPreview
import org.junit.Rule
import org.junit.Test

class LinkRowThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun darkAppThemeGivesDarkRowColorsRegardlessOfSystem() {
        var background = FutabaColors.LightLinkRow
        compose.setContent {
            FutabaTheme(darkTheme = true) {
                background = LocalLinkRowColors.current.background
                LinkRow(LinkPreview("Title", "example.com", "https://example.com"))
            }
        }
        compose.onNodeWithText("Title").assertExists()
        assertThat(background).isEqualTo(FutabaColors.DarkLinkRow)
    }
}
