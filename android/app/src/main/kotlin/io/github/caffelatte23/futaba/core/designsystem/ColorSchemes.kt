package io.github.caffelatte23.futaba.core.designsystem

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme

internal val LightScheme =
    lightColorScheme(
        primary = FutabaColors.Accent,
        onPrimary = FutabaColors.LightText,
        primaryContainer = FutabaColors.Accent,
        onPrimaryContainer = FutabaColors.LightText,
        background = FutabaColors.LightBackground,
        onBackground = FutabaColors.LightText,
        surface = FutabaColors.LightCard,
        onSurface = FutabaColors.LightText,
        onSurfaceVariant = FutabaColors.LightSecondaryText,
    )

internal val DarkScheme =
    darkColorScheme(
        primary = FutabaColors.Accent,
        onPrimary = FutabaColors.DarkBackground,
        primaryContainer = FutabaColors.Accent,
        onPrimaryContainer = FutabaColors.DarkBackground,
        background = FutabaColors.DarkBackground,
        onBackground = FutabaColors.DarkText,
        surface = FutabaColors.DarkCard,
        onSurface = FutabaColors.DarkText,
        onSurfaceVariant = FutabaColors.DarkSecondaryText,
    )
