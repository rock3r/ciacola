package dev.sebastiano.ciacola

import dev.sebastiano.ciacola.core.logging.StartupTrace
import java.awt.GraphicsEnvironment
import kotlin.concurrent.thread

/**
 * Loads the list of system fonts for AWT on a background thread while Studio decodes the deck.
 *
 * The first Swing menu bar measures its items with AWT font metrics. On macOS that loads every
 * installed font through `CFontManager.loadNativeFonts`, which took 0.9 to 1.2 seconds on the UI
 * thread during a cold start, before the stage could draw. AWT keeps the loaded fonts for the
 * whole process, so loading them here first leaves the menu bar nothing to wait for. If the menu
 * bar gets there first, AWT's own lock makes it wait for this load instead of starting another.
 *
 * Getting the graphics environment also starts the AWT toolkit, which Studio needs next anyway.
 * Call [start] only after the `apple.awt.*` system properties are set.
 */
internal object AwtFontPreload {
    fun start(): Thread? {
        if (GraphicsEnvironment.isHeadless()) return null
        return thread(name = "ciacola-awt-font-preload", isDaemon = true) {
            runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames }
            StartupTrace.mark(StartupTrace.AWT_FONTS_LOADED)
        }
    }
}
