package dev.bnorm.storyboard.easel

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import dev.bnorm.storyboard.easel.internal.WindowStateSerializer
import dev.bnorm.storyboard.easel.internal.clampWindowPositionToScreens
import dev.bnorm.storyboard.easel.internal.fitWindowToScreens
import dev.bnorm.storyboard.easel.internal.launchPlacement
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

class WindowStateSerializationTest {

    @Test
    fun negativeWindowCoordinatesDeserializeWithoutResettingSizeTo800x600() {
        val rawJson = """{"placement":"Floating","isMinimized":false,"position":{"x":-180.0,"y":64.0},"size":{"width":1440.0,"height":920.0}}"""
        val decoded = Json.decodeFromString(WindowStateSerializer, rawJson)

        assertEquals(DpSize(1440.dp, 920.dp), decoded.size)
        assertEquals(WindowPosition((-180).dp, 64.dp), decoded.position)

        // Round-trip negative X and negative Y when straddling or on a secondary display
        val tempFile = Files.createTempFile("story-window-", ".json")
        try {
            val saved = WindowState(
                placement = WindowPlacement.Floating,
                isMinimized = false,
                position = WindowPosition((-120).dp, (-20).dp),
                size = DpSize(1440.dp, 920.dp),
            )
            tempFile.writeText(Json.encodeToString(WindowStateSerializer, saved))
            val reloaded = Json.decodeFromString(WindowStateSerializer, Files.readString(tempFile))
            assertEquals(DpSize(1440.dp, 920.dp), reloaded.size)
            assertEquals(WindowPosition((-120).dp, (-20).dp), reloaded.position)
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun clampWindowPositionKeepsOnscreenNegativeMonitorsAndRecoversUnpluggedDisplays() {
        val leftAndPrimaryScreens = listOf(
            Rect(-1920f, 0f, 0f, 1080f),
            Rect(0f, 0f, 1920f, 1080f),
        )
        val onLeftMonitor = WindowPosition((-1500).dp, 80.dp)
        assertEquals(
            onLeftMonitor,
            clampWindowPositionToScreens(onLeftMonitor, DpSize(1280.dp, 800.dp), leftAndPrimaryScreens),
        )

        val primaryOnly = listOf(Rect(0f, 0f, 1920f, 1080f))
        val straddlingEdge = WindowPosition((-180).dp, 64.dp)
        assertEquals(
            straddlingEdge,
            clampWindowPositionToScreens(straddlingEdge, DpSize(1440.dp, 920.dp), primaryOnly),
        )

        val unpluggedPos = WindowPosition((-3400).dp, (-1200).dp)
        val clamped = clampWindowPositionToScreens(unpluggedPos, DpSize(1440.dp, 920.dp), primaryOnly)
        assertEquals(WindowPosition(0.dp, 0.dp), clamped)
    }

    @Test
    fun aWindowSavedOnALargerUnpluggedDisplayFitsTheScreenThatIsLeft() {
        val laptop = listOf(Rect(0f, 0f, 1512f, 982f))
        val saved = DpSize(2300.dp, 1300.dp)
        val fitted = WindowPosition(0.dp, 0.dp) to DpSize(1512.dp, 982.dp)

        assertEquals(fitted, fitWindowToScreens(WindowPosition(1700.dp, 60.dp), saved, laptop), "saved out of sight")
        assertEquals(fitted, fitWindowToScreens(WindowPosition(100.dp, 60.dp), saved, laptop), "saved partly in sight")
        assertEquals(
            WindowPosition(0.dp, 60.dp) to DpSize(1512.dp, 800.dp),
            fitWindowToScreens(WindowPosition(100.dp, 60.dp), DpSize(2300.dp, 800.dp), laptop),
            "a side that fits keeps its size",
        )
    }

    @Test
    fun aWindowWhoseTitleBarIsAboveEveryScreenComesBackIntoReach() {
        // The laptop, and an external display beside it with the same bottom edge. At home that display is
        // 1440 high. Here it is 1080 high, so its top edge is lower.
        val laptop = Rect(0f, 0f, 1512f, 982f)
        val external = Rect(1512f, -98f, 3432f, 982f)
        val size = DpSize(1280.dp, 800.dp)
        val savedNearTheTopAtHome = WindowPosition(1700.dp, (-440).dp)

        assertEquals(
            WindowPosition(1700.dp, (-98).dp) to size,
            fitWindowToScreens(savedNearTheTopAtHome, size, listOf(laptop, external)),
        )
    }

    @Test
    fun aMaximizedWindowThatStartsJustOutsideTheScreenStaysThere() {
        // Windows gives a maximized window these bounds on a 1920 x 1080 screen.
        val position = WindowPosition((-8).dp, (-8).dp)
        assertEquals(
            position,
            clampWindowPositionToScreens(position, DpSize(1936.dp, 1056.dp), listOf(Rect(0f, 0f, 1920f, 1080f))),
        )
    }

    @Test
    fun aWindowThatFitsTheConnectedScreensKeepsItsSizeAndPlace() {
        val laptop = Rect(0f, 0f, 1512f, 982f)
        val external = Rect(1512f, 0f, 4072f, 1440f)
        val halfOff = WindowPosition((-180).dp, 64.dp) to DpSize(1440.dp, 920.dp)
        assertEquals(halfOff, fitWindowToScreens(halfOff.first, halfOff.second, listOf(laptop)))

        val spanning = WindowPosition(200.dp, 40.dp) to DpSize(3000.dp, 900.dp)
        assertEquals(spanning, fitWindowToScreens(spanning.first, spanning.second, listOf(laptop, external)))
        assertEquals(
            WindowPosition.PlatformDefault to DpSize(2300.dp, 1300.dp),
            fitWindowToScreens(WindowPosition.PlatformDefault, DpSize(2300.dp, 1300.dp), listOf(laptop)),
        )
    }

    @Test
    fun aSavedFullScreenWindowLaunchesFloatingWithItsSavedBounds() {
        val rawJson = """{"placement":"Fullscreen","isMinimized":false,"position":{"x":40.0,"y":30.0},"size":{"width":1280.0,"height":720.0}}"""
        val decoded = Json.decodeFromString(WindowStateSerializer, rawJson)

        assertEquals(WindowPlacement.Floating, decoded.placement)
        assertEquals(DpSize(1280.dp, 720.dp), decoded.size)
    }

    @Test
    fun aFullScreenWindowIsWrittenAsFloating() {
        val fullScreen = WindowState(
            placement = WindowPlacement.Fullscreen,
            position = WindowPosition(0.dp, 0.dp),
            size = DpSize(1920.dp, 1080.dp),
        )
        val encoded = Json.encodeToString(WindowStateSerializer, fullScreen)

        assertEquals(WindowPlacement.Floating, Json.decodeFromString(WindowStateSerializer, encoded).placement)
    }

    @Test
    fun maximizedIsStillRestored() {
        assertEquals(WindowPlacement.Maximized, launchPlacement(WindowPlacement.Maximized))
        assertEquals(WindowPlacement.Floating, launchPlacement(WindowPlacement.Fullscreen))
    }
}
