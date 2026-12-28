package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.WindowPlacement
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.EventQueue
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Assume.assumeTrue
import org.junit.Rule

/** A real macOS window whose show ends, or starts again, while the full screen animation still runs. */
class QuickFullscreenShowSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun aShowThatEndsAtOnceLeavesFullscreen(): Unit = runSpectreTest(timeout = 120.seconds) {
        withFloatingStudio("quick-show-end") { router, before ->
            for (showMs in listOf(50L, 250L, 500L, 800L)) {
                assertTrue(router.presentStoryOn(router.screens().first()))
                delay(showMs)
                assertTrue(router.exitStoryFullscreen())
                delay(SETTLE_MS)
                val (placement, bounds) = placeOf(window)
                println("quick end after ${showMs}ms: $placement $bounds, before $before")
                assertEquals(WindowPlacement.Floating, placement, "after a show of $showMs ms")
                assertTrue(isClose(bounds, before), "after a show of $showMs ms: $bounds, before $before")
            }
        }
    }

    @Test
    fun aShowThatStartsAgainAtOnceIsFullscreen(): Unit = runSpectreTest(timeout = 120.seconds) {
        withFloatingStudio("quick-show-restart") { router, before ->
            for (pauseMs in listOf(50L, 300L, 700L)) {
                val screen = router.screens().first()
                assertTrue(router.presentStoryOn(screen))
                delay(2_500)
                assertTrue(router.exitStoryFullscreen())
                delay(pauseMs)
                assertTrue(router.presentStoryOn(screen))
                logPlaces(window)
                val (placement, bounds) = placeOf(window)
                println("restart after ${pauseMs}ms: $placement $bounds")
                assertEquals(WindowPlacement.Fullscreen, placement, "after a pause of $pauseMs ms")
                assertTrue(router.exitStoryFullscreen())
                delay(SETTLE_MS)
                assertTrue(isClose(placeOf(window).second, before), "the window is back in its place")
            }
        }
    }

    private suspend fun withFloatingStudio(worker: String, block: suspend QaStudio.(AwtDisplayRouter, Rectangle) -> Unit) {
        assumeTrue("The full screen animation is a macOS one", System.getProperty("os.name").startsWith("Mac"))
        with(qa.launchStudio(deckId = DeckCatalog.FOUNDATION_ID, timelineDocked = false, worker = worker)) {
            settle()
            val router = AwtDisplayRouter()
            val screen = router.screens().first().bounds
            EventQueue.invokeAndWait {
                window.placement = WindowPlacement.Floating
                window.setBounds(screen.x + 80, screen.y + 80, 1100, 680)
            }
            delay(500)
            try {
                block(router, placeOf(window).second)
            } finally {
                EventQueue.invokeAndWait {
                    if (window.isDisplayable && window.placement == WindowPlacement.Fullscreen) window.placement = WindowPlacement.Floating
                }
                delay(1_500)
            }
        }
    }

    /** Prints each change of the window for [SETTLE_MS]. */
    private suspend fun logPlaces(window: ComposeWindow) {
        val start = System.nanoTime()
        var last: Pair<WindowPlacement, Rectangle>? = null
        while (true) {
            val ms = (System.nanoTime() - start) / 1_000_000
            if (ms > SETTLE_MS) return
            val place = placeOf(window)
            if (place != last) println("  +${ms}ms ${place.first} ${place.second.width}x${place.second.height}")
            last = place
            delay(20)
        }
    }

    private fun placeOf(window: ComposeWindow): Pair<WindowPlacement, Rectangle> {
        lateinit var place: Pair<WindowPlacement, Rectangle>
        EventQueue.invokeAndWait { place = window.placement to window.bounds }
        return place
    }

    private fun isClose(a: Rectangle, b: Rectangle): Boolean =
        abs(a.x - b.x) <= 2 && abs(a.y - b.y) <= 2 && abs(a.width - b.width) <= 2 && abs(a.height - b.height) <= 2

    private companion object {
        /** Longer than the animation and every wait of the router. */
        const val SETTLE_MS = 5_000L
    }
}
