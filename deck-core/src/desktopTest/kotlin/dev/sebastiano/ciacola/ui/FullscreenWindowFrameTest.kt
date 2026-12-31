package dev.sebastiano.ciacola.ui

import javax.swing.JMenu
import javax.swing.JMenuBar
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
}
