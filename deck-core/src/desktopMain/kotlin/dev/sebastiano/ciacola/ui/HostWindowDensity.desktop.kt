package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * The density of the window that hosts this composition, as the window reports it for the screen
 * it is on now. `null` outside a [CiacolaJewelWindow] (for example in headless UI tests).
 *
 * Slide content runs under Storyboard's scene density (`SceneFormat.density`, 2x for Ciacola decks),
 * not under the window's density. Jewel popups take the density of the place where they are
 * composed, so a popup composed on the stage would be drawn at 2x on a 1x screen.
 */
val LocalHostWindowDensity = compositionLocalOf<Density?> { null }

/**
 * Runs [content] with [LocalDensity] set to the host window's density, when one is known.
 *
 * Use it around Jewel popups (`PopupMenu`, `Tooltip`) that are composed inside the stage, so that
 * they match the rest of the window chrome instead of the slide's scene density.
 */
@Composable
fun ProvideHostWindowDensity(content: @Composable () -> Unit) {
    val hostDensity = LocalHostWindowDensity.current
    if (hostDensity == null) {
        content()
    } else {
        CompositionLocalProvider(LocalDensity provides hostDensity, content = content)
    }
}
