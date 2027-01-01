package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.awt.Canvas
import java.awt.Component
import java.awt.Container
import java.awt.Window
import java.beans.PropertyChangeListener

/**
 * Keeps the content of [window] below its menu bar when the window goes to another screen on Linux.
 *
 * Java then sends the bounds of each native surface to the desktop again. For the surface that Compose draws in, it
 * forgets the place of the Swing containers around it. The surface moves to the corner of the window, covers the menu
 * bar, and leaves an empty strip at the bottom. Java tells its listeners about the new screen after that.
 */
@Composable
internal fun KeepContentPlaceOnScreenChange(window: Window) {
    DisposableEffect(window) {
        if (!System.getProperty("os.name").orEmpty().startsWith("Linux")) return@DisposableEffect onDispose {}
        val listener = PropertyChangeListener { window.placeNativeSurfacesAgain { it is Canvas } }
        window.addPropertyChangeListener("graphicsConfiguration", listener)
        onDispose { window.removePropertyChangeListener("graphicsConfiguration", listener) }
    }
}

/** Java only sends a place to the desktop when it changes, so each surface moves away and back. */
internal fun Container.placeNativeSurfacesAgain(isSurface: (Component) -> Boolean) {
    components.forEach { child ->
        if (isSurface(child)) {
            val (x, y) = child.x to child.y
            child.setLocation(x, y + 1)
            child.setLocation(x, y)
        } else if (child is Container) {
            child.placeNativeSurfacesAgain(isSurface)
        }
    }
}
