package dev.bnorm.storyboard.easel

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import dev.bnorm.storyboard.easel.internal.WindowStateSerializer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

/** Which place of a window is saved, and where a window opens again. */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class WindowStatePlaceTest {

    private val laptop = Rect(0f, 0f, 1512f, 982f)
    private val external = Rect(1512f, 0f, 4072f, 1440f)

    private fun savedWidth(file: Path): Float? =
        if (file.exists()) Json.decodeFromString(WindowStateSerializer, file.readText()).size.width.value else null

    private fun ComposeUiTest.waitForSavedWidth(file: Path, width: Float) =
        waitUntil(timeoutMillis = 5_000) { savedWidth(file) == width }

    @Test
    fun aShowDoesNotSaveThePlaceOnTheAudienceScreen() {
        val dir = Files.createTempDirectory("window-show-place")
        try {
            runComposeUiTest {
                val storyFile = dir.resolve("story.json")
                val otherFile = dir.resolve("other.json")
                var presenting by mutableStateOf(false)
                var story: WindowState? = null
                var other: WindowState? = null
                setContent {
                    story = rememberWindowState(storyFile, Json, DefaultStoryWindowSize, persist = true) { presenting }
                    other = rememberWindowState(otherFile, Json, DefaultStoryWindowSize, persist = true) { false }
                }
                waitForSavedWidth(storyFile, 1280f)
                waitForSavedWidth(otherFile, 1280f)
                val before = storyFile.readText()

                // The router moves the floating window to the audience's screen, then goes full screen.
                presenting = true
                waitForIdle()
                for (state in listOf(story!!, other!!)) {
                    state.position = WindowPosition(2100.dp, 300.dp)
                    state.size = DpSize(1100.dp, 700.dp)
                }
                // The other window has no show. Its save shows that this one had the time to be written.
                waitForSavedWidth(otherFile, 1100f)
                assertEquals(before, storyFile.readText(), "A quit now must open Studio where it was")

                story!!.placement = WindowPlacement.Fullscreen
                waitForIdle()
                assertEquals(before, storyFile.readText())

                // After the show the window is saved again.
                story!!.placement = WindowPlacement.Floating
                story!!.size = DpSize(1200.dp, 650.dp)
                presenting = false
                waitForSavedWidth(storyFile, 1200f)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aWindowOpensAgainOnAConnectedScreenAfterItsScreenWentAway() = runComposeUiTest {
        var screens = listOf(laptop, external)
        var visible by mutableStateOf(true)
        val state = WindowState(position = WindowPosition(2000.dp, 100.dp), size = DpSize(1120.dp, 680.dp))
        var openedAt: WindowPosition? = null
        setContent {
            if (visible) {
                OpenOnConnectedScreens(state) { screens }
                val position = state.position
                SideEffect { if (openedAt == null) openedAt = position }
            }
        }
        waitForIdle()
        assertEquals(WindowPosition(2000.dp, 100.dp), state.position, "A connected screen: the exact place stays")

        visible = false
        waitForIdle()
        screens = listOf(laptop)
        openedAt = null
        visible = true
        waitForIdle()

        assertEquals(WindowPosition(392.dp, 100.dp), openedAt, "The window is made at the new place, not moved there")
        assertEquals(WindowPosition(392.dp, 100.dp), state.position)
        assertEquals(DpSize(1120.dp, 680.dp), state.size)
    }

    @Test
    fun anOpenWindowIsLeftAlone() = runComposeUiTest {
        var checks = 0
        val state = WindowState(position = WindowPosition(100.dp, 100.dp), size = DpSize(1120.dp, 680.dp))
        setContent {
            OpenOnConnectedScreens(state) {
                checks++
                listOf(laptop)
            }
        }
        waitForIdle()
        // The author drags the window almost off the screen.
        state.position = WindowPosition(1500.dp, 900.dp)
        waitForIdle()

        assertEquals(WindowPosition(1500.dp, 900.dp), state.position)
        assertEquals(1, checks, "The screens are read once per opening")
    }

    @Test
    fun aWindowThatNeverOpenedKeepsTheDefaultPlace() = runComposeUiTest {
        val state = WindowState(size = DpSize(1120.dp, 680.dp))
        setContent { OpenOnConnectedScreens(state) { listOf(laptop) } }
        waitForIdle()

        assertEquals(WindowPosition.PlatformDefault, state.position)
        assertEquals(DpSize(1120.dp, 680.dp), state.size)
    }
}
