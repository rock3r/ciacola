package dev.bnorm.storyboard.easel

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class WindowStateFirstRunTest {

    private suspend fun ComposeUiTest.settle() {
        repeat(20) {
            waitForIdle()
            withContext(Dispatchers.Default) { delay(15) }
        }
        waitForIdle()
    }

    @Test
    fun firstRunStoryWindowIs16By9() {
        val dir = Files.createTempDirectory("window-first-run")
        try {
            runComposeUiTest {
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        state = rememberWindowState(fileName = "Story", defaultSize = DefaultStoryWindowSize)
                    }
                }
                settle()
                assertEquals(DpSize(1280.dp, 720.dp), state?.size, "First-run Story window must be 16:9")
                assertTrue(dir.resolve("story.json").exists(), "The Story window persists its state")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun neverOpenedSecondaryWindowDoesNotWriteItsStateFile() {
        val dir = Files.createTempDirectory("window-lazy-persist")
        try {
            runComposeUiTest {
                var opened by mutableStateOf(false)
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        state = rememberWindowState(
                            fileName = "Timeline",
                            defaultSize = DpSize(1280.dp, 800.dp),
                            persist = opened,
                        )
                    }
                }
                settle()
                assertEquals(DpSize(1280.dp, 800.dp), state?.size)
                assertFalse(dir.resolve("timeline.json").exists(), "A never-opened window must not write its state")

                opened = true
                settle()
                assertTrue(dir.resolve("timeline.json").exists(), "An opened window persists its state")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aSizeThatLastsAMomentWhileAWriteWaitsIsNotSaved() {
        val dir = Files.createTempDirectory("window-short-lived-size")
        val diskIsFree = CountDownLatch(1)
        try {
            runComposeUiTest {
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        state = rememberWindowState(fileName = "Story", defaultSize = DefaultStoryWindowSize)
                    }
                }
                settle()
                val file = dir.resolve("story.json")
                val before = file.readText()

                // Every thread that could write is busy, so the write of the new size has to wait.
                val busy = CountDownLatch(IO_THREADS)
                repeat(IO_THREADS) {
                    CoroutineScope(Dispatchers.IO).launch {
                        busy.countDown()
                        diskIsFree.await()
                    }
                }
                assertTrue(busy.await(10, TimeUnit.SECONDS), "All IO threads must be busy")
                val wanted = DpSize(1000.dp, 700.dp)
                state!!.size = wanted
                settle()
                assertEquals(before, file.readText())

                // The size changes and goes back while the UI thread is busy, and the write runs in between.
                runOnUiThread {
                    state!!.size = DpSize(990.dp, 707.dp)
                    diskIsFree.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (file.readText() == before && System.nanoTime() < deadline) Thread.sleep(5)
                    state!!.size = wanted
                }
                settle()
                assertEquals(wanted, Json.decodeFromString(WindowStateSerializer, file.readText()).size)
            }
        } finally {
            diskIsFree.countDown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun aMaximizedWindowKeepsTheBoundsItGoesBackToOnDisk() {
        val dir = Files.createTempDirectory("window-maximized-persist")
        try {
            runComposeUiTest {
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        state = rememberWindowState(fileName = "Story", defaultSize = DefaultStoryWindowSize)
                    }
                }
                settle()
                state!!.position = WindowPosition(60.dp, 50.dp)
                state!!.size = DpSize(1100.dp, 700.dp)
                settle()
                mainClock.advanceTimeBy(1_000)

                // Windows moves the window first, and reports the placement with the new size.
                state!!.position = WindowPosition((-8).dp, (-8).dp)
                waitForIdle()
                state!!.placement = WindowPlacement.Maximized
                state!!.size = DpSize(1936.dp, 1048.dp)
                settle()
                mainClock.advanceTimeBy(1_000)
                settle()

                val saved = Json.decodeFromString(WindowStateSerializer, dir.resolve("story.json").readText())
                assertEquals(WindowPlacement.Maximized, saved.placement)
                assertEquals(DpSize(1100.dp, 700.dp), saved.size)
                assertEquals(WindowPosition(60.dp, 50.dp), saved.position)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aWindowMaximizedOnAnotherScreenOpensThereAgain() {
        val onTheRight = WindowState(
            placement = WindowPlacement.Maximized,
            position = WindowPosition(1920.dp, 0.dp),
            size = DpSize(1600.dp, 900.dp),
        )
        val saved = onTheRight.withBoundsToSave(FloatingBounds(WindowPosition(60.dp, 50.dp), DpSize(1000.dp, 1000.dp)))
        assertEquals(WindowPlacement.Maximized, saved.placement)
        assertEquals(DpSize(1000.dp, 900.dp), saved.size)
        assertEquals(WindowPosition(2220.dp, 0.dp), saved.position)
    }

    @Test
    fun goingFullScreenKeepsTheFloatingBoundsOnDisk() {
        val dir = Files.createTempDirectory("window-fullscreen-persist")
        try {
            runComposeUiTest {
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        state = rememberWindowState(fileName = "Story", defaultSize = DefaultStoryWindowSize)
                    }
                }
                settle()
                val file = dir.resolve("story.json")
                val floating = file.readText()

                // Presenting: the window goes full screen and takes the screen's size.
                state!!.placement = WindowPlacement.Fullscreen
                state!!.size = DpSize(1920.dp, 1080.dp)
                settle()

                assertEquals(floating, file.readText(), "Full screen must not replace the floating bounds")
                val relaunched = Json.decodeFromString(WindowStateSerializer, file.readText())
                assertEquals(WindowPlacement.Floating, relaunched.placement)
                assertEquals(DpSize(1280.dp, 720.dp), relaunched.size)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aSaveReplacesTheStateFileAndNeverEmptiesIt() {
        val dir = Files.createTempDirectory("window-atomic-persist")
        try {
            val file = dir.resolve("story.json")
            file.writeText(Json.encodeToString(WindowStateSerializer, WindowState(size = DpSize(900.dp, 500.dp))))
            val before = file.readText()
            // A second name for the same file: it shows whether a save writes into the file or replaces it.
            val older = Files.createLink(dir.resolve("older"), file)
            runComposeUiTest {
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        state = rememberWindowState(fileName = "Story", defaultSize = DefaultStoryWindowSize)
                    }
                }
                settle()
                state!!.size = DpSize(1000.dp, 600.dp)
                settle()
            }
            val saved = Json.decodeFromString(WindowStateSerializer, file.readText())
            assertEquals(DpSize(1000.dp, 600.dp), saved.size)
            assertEquals(before, older.readText(), "The save wrote into the old file, so a quit could leave it empty")
            assertEquals(setOf("older", "story.json"), dir.listDirectoryEntries().map { it.fileName.toString() }.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        /** The most threads that [Dispatchers.IO] uses at a time. */
        val IO_THREADS = maxOf(64, Runtime.getRuntime().availableProcessors())
    }
}
