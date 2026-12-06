package io.github.caffelatte23.futaba.core.designsystem

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme

internal val LightScheme =
    lightColorScheme(
        primary = FutabaColors.Accent,
        onPrimary = FutabaColors.LightText,
        primaryContainer = FutabaColors.Accent,
        onPrimaryContainer = FutabaColors.LightText,
        secondaryContainer = FutabaColors.LightChip,
        onSecondaryContainer = FutabaColors.LightOnChip,
        background = FutabaColors.LightBackground,
        onBackground = FutabaColors.LightText,
        surface = FutabaColors.LightCard,
        surfaceContainerLow = FutabaColors.LightLinkRow,
        tertiary = FutabaColors.LightLinkSecondary, // link row icon and domain (no other use)
        onSurface = FutabaColors.LightText,
        onSurfaceVariant = FutabaColors.LightSecondaryText,
    )

internal val DarkScheme =
    darkColorScheme(
        primary = FutabaColors.Accent,
        onPrimary = FutabaColors.DarkBackground,
        primaryContainer = FutabaColors.Accent,
        onPrimaryContainer = FutabaColors.DarkBackground,
        secondaryContainer = FutabaColors.DarkChip,
        onSecondaryContainer = FutabaColors.DarkOnChip,
        background = FutabaColors.DarkBackground,
        onBackground = FutabaColors.DarkText,
        surface = FutabaColors.DarkCard,
        surfaceContainerLow = FutabaColors.DarkLinkRow,
        tertiary = FutabaColors.DarkLinkSecondary,
        onSurface = FutabaColors.DarkText,
        onSurfaceVariant = FutabaColors.DarkSecondaryText,
    )
