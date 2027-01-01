package dev.sebastiano.ciacola.ui

import java.awt.Point
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class ContentPlaceOnScreenChangeTest {

    private class Recorder : JPanel() {
        val places = mutableListOf<Point>()

        @Deprecated("Swing calls this for each change of the bounds")
        @Suppress("DEPRECATION")
        override fun reshape(x: Int, y: Int, w: Int, h: Int) {
            // Java sends nothing to the desktop for bounds that stay the same.
            if (x != this.x || y != this.y) places.add(Point(x, y))
            super.reshape(x, y, w, h)
        }
    }

    @Test
    fun aSurfaceDeepInTheWindowGoesToItsPlaceAgain() {
        val surface = Recorder().apply { setBounds(3, 0, 100, 50) }
        val around = Recorder().apply { add(surface) }
        val window = JPanel(null).apply { add(around) }
        surface.places.clear()
        around.places.clear()

        window.placeNativeSurfacesAgain { it === surface }

        assertEquals(listOf(Point(3, 1), Point(3, 0)), surface.places)
        assertEquals(emptyList(), around.places)
        assertEquals(100 to 50, surface.width to surface.height)
    }
}
