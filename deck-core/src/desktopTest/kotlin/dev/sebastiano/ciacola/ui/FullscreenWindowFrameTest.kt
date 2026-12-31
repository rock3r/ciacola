package dev.sebastiano.ciacola.ui

import java.awt.BorderLayout
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JPanel
import javax.swing.JRootPane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FullscreenWindowFrameTest {
    @Test
    fun theMenuBarHasNoHeightInFullscreenAndStaysVisibleForItsShortcuts() {
        val bar = JMenuBar().apply { add(JMenu("File")) }
        val before = bar.preferredSize
        assertTrue(before.height > 0)

        bar.collapse()
        assertEquals(0, bar.preferredSize.height)
        assertTrue(bar.isVisible)

        bar.expand()
        assertEquals(before, bar.preferredSize)
    }

    /** On Linux, the window already has its new size when the menu bar gets or loses its height. */
    @Test
    fun theMenuBarGetsItsNewHeightWithoutAChangeOfTheWindowSize() {
        val bar = JMenuBar().apply { add(JMenu("File")) }
        val rootPane = JRootPane().apply { jMenuBar = bar }
        val window = JPanel(BorderLayout()).apply {
            add(rootPane)
            setSize(800, 600)
            addNotify()
            validate()
        }
        val height = bar.height
        assertTrue(height > 0)
        assertEquals(600 - height, rootPane.contentPane.height)

        bar.collapse()
        window.layOutAgain(bar)
        assertEquals(0, bar.height)
        assertEquals(600, rootPane.contentPane.height)

        bar.expand()
        window.layOutAgain(bar)
        assertEquals(height, bar.height)
        assertEquals(600 - height, rootPane.contentPane.height)
    }
}
