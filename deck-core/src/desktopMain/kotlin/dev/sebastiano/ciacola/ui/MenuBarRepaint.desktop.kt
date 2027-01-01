package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import javax.swing.JMenuBar
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

/**
 * Draws [menuBar] again just after its window opened, on Linux only. With the window manager Metacity, the names of the
 * first menus were missing from the first drawing in about one start of ten, until the user opened a menu. The cause
 * is not known.
 */
@Composable
internal fun RepaintMenuBarAfterOpening(osName: String = System.getProperty("os.name").orEmpty(), menuBar: () -> JMenuBar?) {
    LaunchedEffect(Unit) {
        if (!osName.startsWith("Linux")) return@LaunchedEffect
        for (wait in MENU_BAR_REPAINTS) {
            delay(wait)
            menuBar()?.repaint()
        }
    }
}

/** The second one is for a slow computer, where the window is not there yet at the first one. */
private val MENU_BAR_REPAINTS = listOf(700.milliseconds, 2_000.milliseconds)
