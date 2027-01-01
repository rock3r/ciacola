package dev.sebastiano.ciacola.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals

/** A new window on Linux draws its menu bar again, because names can be missing from the first drawing. */
@OptIn(ExperimentalTestApi::class)
class MenuBarRepaintTest {
    private class CountingMenuBar : JMenuBar() {
        var repaints = 0

        override fun repaint() {
            repaints++
        }
    }

    private fun repaintsOn(osName: String): Int {
        val bar = CountingMenuBar()
        runComposeUiTest {
            mainClock.autoAdvance = false
            bar.repaints = 0
            setContent { RepaintMenuBarAfterOpening(osName) { bar } }
            mainClock.advanceTimeBy(10_000)
        }
        return bar.repaints
    }

    @Test
    fun onlyLinuxDrawsTheMenuBarAgain() {
        assertEquals(2, repaintsOn("Linux"))
        assertEquals(0, repaintsOn("Windows 11"))
        assertEquals(0, repaintsOn("Mac OS X"))
    }

    /** The bar comes after the window, and some windows have none. */
    @Test
    fun theMenuBarCanComeLater() = runComposeUiTest {
        mainClock.autoAdvance = false
        var bar: CountingMenuBar? = null
        setContent { RepaintMenuBarAfterOpening("Linux") { bar } }
        mainClock.advanceTimeBy(1_000)
        bar = CountingMenuBar().apply { repaints = 0 }
        mainClock.advanceTimeBy(10_000)
        assertEquals(1, bar.repaints)
    }
}
