@file:Suppress("ktlint:standard:filename", "MatchingDeclarationName") // file name fixed by the plan (Theme/Color/Type)

package io.github.caffelatte23.futaba.core.designsystem

import androidx.compose.ui.graphics.Color

/** The only place color literals may live (enforced by detekt ForbiddenMethodCall). */
object FutabaColors {
    val Accent = Color(0xFFFFC83D)

    val LightBackground = Color(0xFFF4F4F0)
    val LightText = Color(0xFF161616)
    val LightSecondaryText = Color(0xFF5C5C57)
    val LightCard = Color(0xFFFFFFFF)

    // Dark secondary text and card are not in the design yet (screen 07 only fixes background, text, accent).
    val DarkBackground = Color(0xFF161616)
    val DarkText = Color(0xFFF4F4F0)
    val DarkSecondaryText = Color(0xFFA8A8A0)
    val DarkCard = Color(0xFF222222)

    // Picked-label chip in the composer (the accent yellow, dimmed on dark and tinted on light).
    // Link row inside a note card (title and domain of the first URL).
    val LightLinkRow = Color(0xFFF4F4F0)
    val DarkLinkRow = Color(0xFF1A1A1A)
    val LightLinkSecondary = Color(0xFF6B6B64)
    val DarkLinkSecondary = Color(0xFFA3A39C)

    val DarkChip = Color(0xFF3A331D)
    val DarkOnChip = Color(0xFFF5D98A)
    val LightChip = Color(0xFFFBEFC4)
    val LightOnChip = Color(0xFF5A4500)
    val DarkRecallAccent = Color(0xFFF5C95C)
    val DarkRecallText = Color(0xFFECECE6)
    val DarkRecallSecondaryText = Color(0xFFA3A39C)
    val DarkRecallLabelBackground = Color(0xFF3A331D)
    val DarkRecallLabelText = Color(0xFFF5D98A)
}
