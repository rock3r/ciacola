package dev.sebastiano.ciacola.review

// Temporary bridge, see this module's build file. These were members of DeckTheme in deck-core.

import androidx.compose.material.Colors
import androidx.compose.material.Typography
import androidx.compose.material.darkColors
import androidx.compose.material.lightColors
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.theme.DeckTheme

fun DeckTheme.toMaterialColors(): Colors = if (isLight) {
    lightColors(
        primary = colors.accent,
        secondary = colors.secondary,
        background = colors.background,
        surface = colors.surface,
        onPrimary = colors.onAccent,
        onSecondary = Color(0xFF101318),
        onBackground = colors.foreground,
        onSurface = colors.foreground,
        error = colors.danger,
    )
} else {
    darkColors(
        primary = colors.accent,
        secondary = colors.secondary,
        background = colors.background,
        surface = colors.surface,
        onPrimary = colors.onAccent,
        onSecondary = colors.background,
        onBackground = colors.foreground,
        onSurface = colors.foreground,
        error = colors.danger,
    )
}

fun DeckTheme.toMaterialTypography(): Typography = Typography(
    defaultFontFamily = typography.bodyFontFamily,
    h1 = typography.title,
    h2 = typography.heading,
    h3 = typography.subheading,
    body1 = typography.body,
    body2 = typography.callout,
    caption = typography.eyebrow,
)
