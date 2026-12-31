package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.window.WindowPlacement
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

/** Compose reads the placement of a window in its `componentResized` listener, as the listener here does. */
class ChangePlacementTest {
    private var placement = WindowPlacement.Floating
    private val seen = mutableListOf<WindowPlacement>()
    private val window = JPanel().apply {
        addComponentListener(
            object : ComponentAdapter() {
                override fun componentResized(event: ComponentEvent) {
                    seen.add(placement)
                }
            },
        )
    }

    private fun change(to: WindowPlacement, isMacOs: Boolean = false) =
        changePlacement(window, isMacOs, { placement }) { placement = to }

    @Test
    fun aWindowThatKeepsItsSizeStillTellsItsListenersAboutFullscreen() {
        change(WindowPlacement.Fullscreen)
        change(WindowPlacement.Floating)
        assertEquals(listOf(WindowPlacement.Fullscreen, WindowPlacement.Floating), seen)
    }

    @Test
    fun nothingIsSentWhenThePlacementStaysTheSameOrMacOsAnimatesTheChange() {
        change(WindowPlacement.Floating)
        change(WindowPlacement.Fullscreen, isMacOs = true)
        assertEquals(emptyList(), seen)
    }
}
