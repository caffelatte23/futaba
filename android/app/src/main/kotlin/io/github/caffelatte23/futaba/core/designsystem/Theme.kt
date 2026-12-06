package io.github.caffelatte23.futaba.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.glance.material3.ColorProviders

internal val FutabaWidgetColors = ColorProviders(light = LightScheme, dark = DarkScheme)

internal val FutabaRecallWidgetColors =
    ColorProviders(
        light = LightScheme,
        dark =
            DarkScheme.copy(
                primary = FutabaColors.DarkRecallAccent,
                onBackground = FutabaColors.DarkRecallText,
                onSurfaceVariant = FutabaColors.DarkRecallSecondaryText,
            ),
    )

@Composable
fun FutabaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = FutabaTypography,
    ) {
        CompositionLocalProvider(LocalLinkRowColors provides linkRowColors(darkTheme), content = content)
    }
}
