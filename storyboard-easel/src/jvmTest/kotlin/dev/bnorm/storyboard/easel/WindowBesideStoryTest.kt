package dev.bnorm.storyboard.easel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import kotlin.test.Test
import kotlin.test.assertEquals

/** Where a window opens that must not cover the slides. */
@OptIn(ExperimentalTestApi::class)
class WindowBesideStoryTest {

    private val size = DpSize(440.dp, 680.dp)
    private val minimum = DpSize(420.dp, 480.dp)
    private val largeScreen = Rect(0f, 30f, 1920f, 1040f)

    private fun place(story: Rect, screen: Rect = largeScreen) = placeBesideStory(StoryPlace(story, screen), size, minimum)

    @Test
    fun itGoesToTheRightOfTheStoryWindow() {
        assertEquals(WindowPosition(1388.dp, 130.dp) to size, place(Rect(100f, 130f, 1380f, 850f)))
    }

    @Test
    fun itGoesToTheLeftWhenOnlyThatSideHasRoom() {
        assertEquals(WindowPosition(152.dp, 130.dp) to size, place(Rect(600f, 130f, 1880f, 850f)))
    }

    @Test
    fun itGetsNarrowerBeforeItCoversTheStoryWindow() {
        assertEquals(WindowPosition(1488.dp, 130.dp) to DpSize(432.dp, 680.dp), place(Rect(200f, 130f, 1480f, 850f)))
        assertEquals(WindowPosition(0.dp, 130.dp) to DpSize(422.dp, 680.dp), place(Rect(430f, 130f, 1900f, 850f)))
    }

    @Test
    fun withoutRoomItOpensSmallInTheCornerWithMoreRoom() {
        val laptop = Rect(0f, 33f, 1512f, 982f)
        assertEquals(WindowPosition(1092.dp, 502.dp) to minimum, place(Rect(100f, 113f, 1380f, 833f), laptop))
        assertEquals(WindowPosition(0.dp, 502.dp) to minimum, place(Rect(200f, 113f, 1480f, 833f), laptop))
        assertEquals(WindowPosition(1092.dp, 502.dp) to minimum, place(laptop, laptop))
        // A maximized window on Windows starts at -8 and ends 8 past the screen.
        assertEquals(WindowPosition(1500.dp, 560.dp) to minimum, place(Rect(-8f, -8f, 1928f, 1048f)))
    }

    @Test
    fun itStaysOnTheScreenOfTheStoryWindow() {
        val onTheRight = Rect(1920f, 0f, 3840f, 1080f)
        assertEquals(WindowPosition(3308.dp, 400.dp) to size, place(Rect(2020f, 500f, 3300f, 1220f), onTheRight))
        val small = Rect(0f, 0f, 400f, 300f)
        assertEquals(WindowPosition(0.dp, 0.dp) to DpSize(400.dp, 300.dp), place(small, small))
    }

    @Test
    fun onlyAWindowWithoutAPlaceIsMoved() = runComposeUiTest {
        val fresh = WindowState(size = size)
        val moved = WindowState(position = WindowPosition(40.dp, 50.dp), size = DpSize(900.dp, 700.dp))
        var story by mutableStateOf(Rect(100f, 130f, 1380f, 850f))
        var open by mutableStateOf(true)
        setContent {
            if (open) {
                for (state in listOf(fresh, moved)) OpenBesideStory(state, minimum) { StoryPlace(story, largeScreen) }
            }
        }
        waitForIdle()
        assertEquals(WindowPosition(1388.dp, 130.dp), fresh.position)
        assertEquals(size, fresh.size)
        assertEquals(WindowPosition(40.dp, 50.dp), moved.position)
        assertEquals(DpSize(900.dp, 700.dp), moved.size)

        // The author moves the window and opens it again later: it stays where it was left.
        fresh.position = WindowPosition(300.dp, 200.dp)
        open = false
        waitForIdle()
        story = Rect(600f, 130f, 1880f, 850f)
        open = true
        waitForIdle()
        assertEquals(WindowPosition(300.dp, 200.dp), fresh.position)
    }
}
