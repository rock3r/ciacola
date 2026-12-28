package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.window.WindowPlacement
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Shows that start or end while macOS still animates the full screen change before it. */
class AwtDisplayRouterQuickShowTest {

    private val display = DisplayScreenInfo("d1", "Display 1 (1920×1080 · Primary)", Rectangle(0, 0, 1920, 1080), true)
    private val authorBounds = Rectangle(100, 80, 1280, 720)
    private val scheduler = VirtualTransitionScheduler()

    /** macOS can leave the window at the screen's size when it leaves full screen. */
    private val story = FakeWindowTarget("Talk - Story", authorBounds).apply {
        nowMsProvider = { scheduler.nowMs }
        fullscreenFills = listOf(display.bounds)
        simulatedFullscreenEnterDurationMs = 700L
        simulatedFullscreenExitDurationMs = 800L
        setFloatingRestoreBounds(display.bounds)
    }

    private val other = DisplayScreenInfo("d2", "Display 2", Rectangle(1920, 0, 1920, 1080), false)
    private var screens = listOf(display)
    private val windows = mutableListOf(story)

    private val router = AwtDisplayRouter(
        targetLister = { windows },
        screensProvider = { screens },
        scheduler = scheduler,
        clockMillis = { scheduler.nowMs },
        isMacOs = true,
    )

    private fun assertAuthorsWindowIsBack() {
        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(authorBounds, story.bounds)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun aShowThatStartsWhileTheLastOneLeavesFullscreenRunsFullscreen() {
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(300L)
        assertEquals(WindowPlacement.Fullscreen, story.placement, "macOS still reports full screen during the exit")

        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertEquals(WindowPlacement.Fullscreen, story.placement, "The second show is full screen")
        assertEquals(1, story.placementChanges.count { it == WindowPlacement.Floating }, "The exit is asked for once")

        story.setFloatingRestoreBounds(display.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(10_000L)
        assertAuthorsWindowIsBack()
    }

    @Test
    fun aShowThatStartsWhenMacOsAlreadyReportsTheExitAsDoneRunsFullscreen() {
        story.keepPlacementFullscreenDuringExit = false
        story.ignoresEnterDuringExit = true
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(50L)
        assertEquals(WindowPlacement.Floating, story.placement)

        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertEquals(WindowPlacement.Fullscreen, story.placement, "The second show is full screen")

        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(10_000L)
        assertAuthorsWindowIsBack()
    }

    /** The Presenter window opens a few frames after the show starts, and then moves to its screen. */
    @Test
    fun movingThePresenterWindowKeepsTheSecondRequestOfTheSlidesWindow() {
        story.keepPlacementFullscreenDuringExit = false
        story.ignoresEnterDuringExit = true
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(50L)

        assertTrue(router.placePresenterOn(other))
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(100L)
        val presenter = FakeWindowTarget("Talk - Presenter", Rectangle(200, 200, 900, 600))
        windows += presenter
        scheduler.advanceBy(10_000L)

        assertTrue(other.bounds.contains(presenter.bounds), "The Presenter window moved")
        assertEquals(WindowPlacement.Fullscreen, story.placement, "The second show is full screen")
    }

    @Test
    fun aShowThatEndsBeforeTheSecondRequestStaysEnded() {
        story.keepPlacementFullscreenDuringExit = false
        story.ignoresEnterDuringExit = true
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(50L)
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(200L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(10_000L)
        assertAuthorsWindowIsBack()
    }

    @Test
    fun aShowThatEndsWhileItGoesFullscreenLeavesFullscreen() {
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(200L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(10_000L)
        assertAuthorsWindowIsBack()
    }

    @Test
    fun aShowThatEndsBeforeTheWindowReportsFullscreenLeavesFullscreen() {
        story.reportsFullscreenDuringEnter = false
        story.simulatedFullscreenEnterDurationMs = 1_000L
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(100L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(10_000L)
        assertAuthorsWindowIsBack()
    }

    private fun useTwoScreens() {
        screens = listOf(display, other)
        story.fullscreenFills = screens.map { it.bounds }
        story.setFloatingRestoreBounds(authorBounds)
    }

    /** macOS ignored the exit of the first show, so the window is still full screen on the first screen. */
    @Test
    fun aShowThatStartsOnAnotherScreenAfterAnIgnoredExitMovesThere() {
        useTwoScreens()
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(200L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(700L)
        assertTrue(router.presentStoryOn(other))
        scheduler.advanceBy(10_000L)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(other.bounds, story.bounds, "The show is on the second screen")
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun aShowThatChangesItsScreenWhileItGoesFullscreenMovesThere() {
        useTwoScreens()
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(200L)
        assertTrue(router.presentStoryOn(other))
        scheduler.advanceBy(10_000L)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(other.bounds, story.bounds, "The show is on the second screen")
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun aShowThatStartsOnTheSameScreenAfterAnIgnoredExitStaysFullscreen() {
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(200L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(700L)
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(1, story.placementChanges.count { it == WindowPlacement.Floating }, "The window does not leave and come back")
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun theEndOfTheLastShowDoesNotEndAShowThatStartsAgainOnTheSameScreen() {
        // The window reports full screen only after the entry, so the end of the first show asks for no exit yet.
        story.reportsFullscreenDuringEnter = false
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(200L)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(700L)
        assertEquals(WindowPlacement.Fullscreen, story.placement, "The entry of the first show is over")
        assertTrue(router.presentStoryOn(display))
        scheduler.advanceBy(10_000L)
        assertEquals(WindowPlacement.Fullscreen, story.placement, "The second show runs")

        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(10_000L)
        assertAuthorsWindowIsBack()
    }
}
