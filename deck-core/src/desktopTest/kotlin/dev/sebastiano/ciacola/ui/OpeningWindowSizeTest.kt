package dev.sebastiano.ciacola.ui

import androidx.compose.ui.window.WindowPlacement
import java.awt.Dimension
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OpeningWindowSizeTest {
    private var now = 0L
    private val wanted = Dimension(1280, 720)
    private val withFrame = Dimension(1270, 727)
    private val opening = OpeningWindowSize(wanted) { now }

    @Test
    fun aWindowThatTheDesktopChangesWhileItOpensGetsItsSizeBack() {
        assertEquals(wanted, opening.correction(withFrame, WindowPlacement.Floating))
        assertNull(opening.correction(wanted, WindowPlacement.Floating))

        opening.onOpened()
        now = OpeningWindowSize.OPENING_MS - 1
        assertEquals(wanted, opening.correction(withFrame, WindowPlacement.Floating))
    }

    @Test
    fun aLaterChangeOfTheSizeIsTheUsersOwn() {
        opening.onOpened()
        now = OpeningWindowSize.OPENING_MS
        assertNull(opening.correction(withFrame, WindowPlacement.Floating))
    }

    @Test
    fun aMaximizedOrFullscreenWindowKeepsItsSize() {
        assertNull(opening.correction(Dimension(1920, 1080), WindowPlacement.Maximized))
        assertNull(opening.correction(Dimension(1920, 1080), WindowPlacement.Fullscreen))
    }

    @Test
    fun aDesktopThatDecidesTheSizeItselfWins() {
        repeat(OpeningWindowSize.MAX_CORRECTIONS) {
            assertEquals(wanted, opening.correction(withFrame, WindowPlacement.Floating))
        }
        assertNull(opening.correction(withFrame, WindowPlacement.Floating))
    }
}
