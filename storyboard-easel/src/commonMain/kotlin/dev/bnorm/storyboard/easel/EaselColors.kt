package dev.bnorm.storyboard.easel

// Ciacola addition: the Easel chrome reads its colours from here instead of the Material theme.
// The light and dark defaults match the Material `lightColors()` and `darkColors()` defaults.

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Colours of the Easel chrome: overlays, overview, assistant and export popups. */
@Immutable
class EaselColors(
    val primary: Color,
    val onPrimary: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val error: Color,
    val isLight: Boolean,
) {
    companion object {
        fun light(
            primary: Color = Color(0xFF6200EE),
            onPrimary: Color = Color.White,
            background: Color = Color.White,
            onBackground: Color = Color.Black,
            surface: Color = Color.White,
            onSurface: Color = Color.Black,
            error: Color = Color(0xFFB00020),
        ): EaselColors = EaselColors(primary, onPrimary, background, onBackground, surface, onSurface, error, isLight = true)

        fun dark(
            primary: Color = Color(0xFFBB86FC),
            onPrimary: Color = Color.Black,
            background: Color = Color(0xFF121212),
            onBackground: Color = Color.White,
            surface: Color = Color(0xFF121212),
            onSurface: Color = Color.White,
            error: Color = Color(0xFFCF6679),
        ): EaselColors = EaselColors(primary, onPrimary, background, onBackground, surface, onSurface, error, isLight = false)
    }
}

/** The [EaselColors] that the Easel chrome uses. Hosts provide it to theme the chrome. */
val LocalEaselColors: ProvidableCompositionLocal<EaselColors> = staticCompositionLocalOf { EaselColors.light() }
