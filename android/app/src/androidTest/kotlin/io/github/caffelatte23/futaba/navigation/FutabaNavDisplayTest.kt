package io.github.caffelatte23.futaba.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.navigation3.runtime.entryProvider
import com.google.common.truth.Truth.assertThat
import io.github.caffelatte23.futaba.core.designsystem.FutabaTheme
import org.junit.Rule
import org.junit.Test

class FutabaNavDisplayTest {
    @get:Rule val compose = createComposeRule()

    // The incoming screen has no background of its own, like Stream / Detail / Search.
    @Test
    fun incomingTransparentScreenDoesNotShowTheOneUnderneathMidSlide() {
        val backStack = mutableStateListOf<Any>("a")
        var background = Color.Unspecified
        compose.setContent {
            FutabaTheme {
                background = MaterialTheme.colorScheme.background
                FutabaNavHost(
                    backStack = backStack,
                    onBack = { backStack.removeLastOrNull() },
                    entryProvider =
                        entryProvider {
                            entry<String> { Box(Modifier.fillMaxSize().background(Color.Red)) }
                            entry<Int> { Box(Modifier.fillMaxSize()) }
                        },
                )
            }
        }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { backStack.add(1) }
        compose.mainClock.advanceTimeBy(150)

        val image = compose.onRoot().captureToImage()
        val map = image.toPixelMap()
        // Mid-slide: the old screen (red) has only moved 1/8 width, so the left edge still shows it.
        assertThat(map[image.width / 16, image.height / 2].toArgb()).isEqualTo(Color.Red.toArgb())
        // Three quarters across, both screens overlap; the transparent incoming one must hide the red.
        assertThat(map[image.width * 3 / 4, image.height / 2].toArgb()).isEqualTo(background.toArgb())
    }
}
