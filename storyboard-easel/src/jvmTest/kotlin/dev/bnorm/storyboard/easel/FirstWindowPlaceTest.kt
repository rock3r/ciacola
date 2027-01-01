package dev.bnorm.storyboard.easel

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A window that opens for the first time is completely on the screen. */
@OptIn(ExperimentalTestApi::class)
class FirstWindowPlaceTest {

    /** A screen of 1920 x 1080 pixels at 150%, with the taskbar at the bottom. */
    private val scaledLaptop = Rect(0f, 0f, 1280f, 672f)

    @Test
    fun aWindowLargerThanTheScreenTakesTheScreensSize() = runComposeUiTest {
        val state = WindowState(size = DefaultStoryWindowSize)
        var openedAt: Pair<WindowPosition, DpSize>? = null
        setContent {
            OpenInsideScreen(state) { scaledLaptop }
            if (openedAt == null) openedAt = state.position to state.size
        }
        waitForIdle()

        val wanted = WindowPosition(0.dp, 0.dp) to DpSize(1280.dp, 672.dp)
        assertEquals(wanted, openedAt, "The window is made with these bounds, not changed later")
        assertEquals(wanted, state.position to state.size)
    }

    @Test
    fun aWindowThatOnlyJustFitsOpensInTheMiddle() {
        // A Mac screen of 1440 x 900 with the menu bar and the Dock.
        val usable = Rect(0f, 25f, 1440f, 825f)
        assertEquals(
            WindowPosition(80.dp, 65.dp) to DefaultStoryWindowSize,
            fitFirstWindow(DefaultStoryWindowSize, usable),
        )
    }

    @Test
    fun aWindowWithEnoughRoomLeavesThePlaceToTheSystem() {
        assertNull(fitFirstWindow(DefaultStoryWindowSize, Rect(0f, 0f, 1920f, 1032f)))
    }

    @Test
    fun aWindowWithAPlaceKeepsIt() = runComposeUiTest {
        val state = WindowState(position = WindowPosition(300.dp, 200.dp), size = DefaultStoryWindowSize)
        setContent { OpenInsideScreen(state) { scaledLaptop } }
        waitForIdle()

        assertEquals(WindowPosition(300.dp, 200.dp), state.position)
        assertEquals(DefaultStoryWindowSize, state.size)
    }
}
