@file:Suppress("ktlint:compose:compositionlocal-allowlist") // LocalLinkRowColors is set only by FutabaTheme

package io.github.caffelatte23.futaba.core.designsystem

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Background and secondary (icon, domain) colours of the link row, resolved per app theme. */
data class LinkRowColors(
    val background: Color,
    val secondary: Color,
)

internal fun linkRowColors(darkTheme: Boolean) =
    if (darkTheme) {
        LinkRowColors(FutabaColors.DarkLinkRow, FutabaColors.DarkLinkSecondary)
    } else {
        LinkRowColors(FutabaColors.LightLinkRow, FutabaColors.LightLinkSecondary)
    }

@Suppress("CompositionLocalAllowlist") // set only by FutabaTheme
val LocalLinkRowColors = staticCompositionLocalOf { linkRowColors(darkTheme = true) }
