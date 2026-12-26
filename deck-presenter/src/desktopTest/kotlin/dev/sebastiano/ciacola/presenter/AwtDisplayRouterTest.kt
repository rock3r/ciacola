package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.window.WindowPlacement
import java.awt.Dimension
import java.awt.GraphicsDevice
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AwtDisplayRouterTest {

    private class FakeWindowTarget(
        override val title: String,
        initialBounds: Rectangle,
        initialPlacement: WindowPlacement = WindowPlacement.Floating,
        override val minimumSize: Dimension? = Dimension(640, 420),
    ) : DisplayWindowTarget {
        override val key: Any = this
        override var isShowing: Boolean = true
        override var isDisplayable: Boolean = true
        override val screenDevice: GraphicsDevice? = null

        private var _placement: WindowPlacement = initialPlacement
        private var _bounds: Rectangle = Rectangle(initialBounds)

        /** Optional macOS-style fullscreen exit latency in ms after [placement] switches to Floating. */
        var simulatedFullscreenExitDurationMs: Long = 0L

        /** Simulates macOS reporting `placement == Fullscreen` until the Space exit animation completes. */
        var keepPlacementFullscreenDuringExit: Boolean = true

        /** Optional number of initial [setBounds] calls to ignore (e.g. window-manager clamping). */
        var clampSetBoundsCount: Int = 0

        var fullscreenEnteredOnBounds: Rectangle? = null
        val setBoundsCalls = mutableListOf<Rectangle>()
        val placementChanges = mutableListOf<WindowPlacement>()

        private var floatingRestoreBounds: Rectangle = Rectangle(120, 80, 1280, 720)
        private var exitStartedAtMs: Long? = null
        var nowMsProvider: () -> Long = { 0L }

        /** The screens a maximized window fills. Empty: maximizing leaves the bounds alone. */
        var maximizesOn: List<Rectangle> = emptyList()

        fun setFloatingRestoreBounds(bounds: Rectangle) {
            floatingRestoreBounds = Rectangle(bounds)
        }

        private fun syncAsyncExitIfComplete() {
            val exitStart = exitStartedAtMs ?: return
            if ((nowMsProvider() - exitStart) >= simulatedFullscreenExitDurationMs) {
                _placement = WindowPlacement.Floating
                _bounds = Rectangle(floatingRestoreBounds)
                exitStartedAtMs = null
            }
        }

        override var placement: WindowPlacement
            get() {
                syncAsyncExitIfComplete()
                return _placement
            }
            set(value) {
                syncAsyncExitIfComplete()
                val previous = _placement
                placementChanges += value
                if (previous == WindowPlacement.Fullscreen && value == WindowPlacement.Floating) {
                    if (simulatedFullscreenExitDurationMs > 0L) {
                        exitStartedAtMs = nowMsProvider()
                        if (!keepPlacementFullscreenDuringExit) {
                            _placement = WindowPlacement.Floating
                        }
                    } else {
                        _placement = WindowPlacement.Floating
                        _bounds = Rectangle(floatingRestoreBounds)
                        exitStartedAtMs = null
                    }
                } else {
                    _placement = value
                    if (value == WindowPlacement.Maximized) {
                        val centerX = _bounds.x + _bounds.width / 2
                        val centerY = _bounds.y + _bounds.height / 2
                        maximizesOn.firstOrNull { it.contains(centerX, centerY) }?.let { _bounds = Rectangle(it) }
                    }
                    if (value == WindowPlacement.Fullscreen) {
                        exitStartedAtMs = null
                        fullscreenEnteredOnBounds = Rectangle(_bounds)
                    } else if (value == WindowPlacement.Floating && previous == WindowPlacement.Maximized) {
                        _bounds = Rectangle(floatingRestoreBounds)
                    }
                }
            }

        override val bounds: Rectangle
            get() {
                syncAsyncExitIfComplete()
                return Rectangle(_bounds)
            }

        override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
            syncAsyncExitIfComplete()
            val next = Rectangle(x, y, width, height)
            setBoundsCalls += next
            if (clampSetBoundsCount > 0) {
                clampSetBoundsCount--
                return
            }
            // Simulate Cocoa clamping setBounds while a Space exit animation is still active or Maximized/Fullscreen.
            if (exitStartedAtMs == null && _placement == WindowPlacement.Floating) {
                _bounds = next
                floatingRestoreBounds = Rectangle(next)
            }
        }
    }

    private class VirtualTransitionScheduler : DisplayTransitionScheduler {
        private data class ScheduledTask(
            val runAtMs: Long,
            val order: Long,
            val block: () -> Unit,
            var cancelled: Boolean = false,
        )

        var nowMs: Long = 0L
            private set
        private var nextOrder = 0L
        private val tasks = mutableListOf<ScheduledTask>()

        val activeTaskCount: Int
            get() = tasks.count { !it.cancelled }

        override fun runOnEdt(block: () -> Unit) {
            block()
        }

        override fun scheduleOnce(delayMs: Int, block: () -> Unit): ScheduledHandle {
            val task = ScheduledTask(
                runAtMs = nowMs + delayMs.coerceAtLeast(0),
                order = nextOrder++,
                block = block,
            )
            tasks += task
            return ScheduledHandle { task.cancelled = true }
        }

        fun advanceBy(deltaMs: Long) {
            val targetMs = nowMs + deltaMs.coerceAtLeast(0L)
            while (true) {
                val next = tasks
                    .filter { !it.cancelled && it.runAtMs <= targetMs }
                    .minWithOrNull(compareBy<ScheduledTask> { it.runAtMs }.thenBy { it.order })
                    ?: break
                nowMs = next.runAtMs
                tasks.remove(next)
                next.block()
            }
            nowMs = targetMs
        }

        fun drain(maxAdvanceMs: Long = 10_000L) {
            val limit = nowMs + maxAdvanceMs
            while (true) {
                val next = tasks
                    .filter { !it.cancelled && it.runAtMs <= limit }
                    .minWithOrNull(compareBy<ScheduledTask> { it.runAtMs }.thenBy { it.order })
                    ?: break
                nowMs = next.runAtMs
                tasks.remove(next)
                next.block()
            }
        }
    }

    private val display1 = DisplayScreenInfo("d1", "Display 1 (1920×1080 · Primary)", Rectangle(0, 0, 1920, 1080), true)
    private val display2 = DisplayScreenInfo("d2", "Display 2 (2560×1440)", Rectangle(1920, 0, 2560, 1440), false)

    private fun createRouter(
        windows: List<FakeWindowTarget>,
        screens: List<DisplayScreenInfo> = listOf(display1, display2),
        scheduler: VirtualTransitionScheduler = VirtualTransitionScheduler(),
        isMacOs: Boolean = true,
        timings: DisplayTransitionTimings = DisplayTransitionTimings(),
    ): AwtDisplayRouter {
        windows.forEach { it.nowMsProvider = { scheduler.nowMs } }
        return AwtDisplayRouter(
            targetLister = { windows.filter { it.isShowing } },
            screensProvider = { screens },
            scheduler = scheduler,
            clockMillis = { scheduler.nowMs },
            isMacOs = isMacOs,
            timings = timings,
        )
    }

    @Test
    fun presentStoryOnFloatingWindowRelocatesSettlesAndEntersFullscreen() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(2560, 360, 1280, 720), story.bounds)

        scheduler.advanceBy(149L)
        assertEquals(WindowPlacement.Floating, story.placement)

        scheduler.advanceBy(1L)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(Rectangle(2560, 360, 1280, 720), story.fullscreenEnteredOnBounds)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun swapAudienceAndPresenterWaitsForMacOsFullscreenExitBeforeRelocatingStory() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display2.bounds, WindowPlacement.Fullscreen).apply {
            simulatedFullscreenExitDurationMs = 800L
        }
        val presenter = FakeWindowTarget(
            title = "Ciacola - Presenter",
            initialBounds = Rectangle(200, 140, 1120, 680),
            minimumSize = Dimension(760, 500),
        )
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertTrue(router.swapAudienceAndPresenter())

        // Presenter moves to Display 2 immediately; Story has begun exiting Fullscreen on Display 2.
        assertTrue(display2.bounds.contains(presenter.bounds.x + presenter.bounds.width / 2, presenter.bounds.y + presenter.bounds.height / 2))
        assertEquals(WindowPlacement.Floating, presenter.placement)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertTrue(story.setBoundsCalls.isEmpty(), "Story must not relocate while macOS fullscreen Space exit is in progress")

        // Still mid-transition at 760ms -> must not relocate or enter fullscreen yet.
        scheduler.advanceBy(760L)
        assertTrue(story.setBoundsCalls.isEmpty(), "Story must stay unmoved until fullscreen exit completes")
        assertEquals(WindowPlacement.Fullscreen, story.placement)

        // At 800ms exit completes -> Floating, then postExitSettleMs (120ms) runs before relocating to Display 1.
        scheduler.advanceBy(40L)
        assertEquals(WindowPlacement.Floating, story.placement)
        assertTrue(story.setBoundsCalls.isEmpty(), "Must allow post-exit settle after leaving fullscreen bounds")

        // The restored floating window is already on Display 1, so Story enters Fullscreen there
        // without being moved first.
        scheduler.advanceBy(120L)
        assertTrue(story.setBoundsCalls.isEmpty())
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        val entered = story.fullscreenEnteredOnBounds!!
        assertTrue(display1.bounds.contains(entered.x + entered.width / 2, entered.y + entered.height / 2))
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun swapWhenBothWindowsStartFullscreenExitsBothCleanlyAndKeepsPresenterFloating() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen).apply {
            simulatedFullscreenExitDurationMs = 750L
        }
        val presenter = FakeWindowTarget(
            title = "Ciacola - Presenter",
            initialBounds = display2.bounds,
            initialPlacement = WindowPlacement.Fullscreen,
            minimumSize = Dimension(760, 500),
        ).apply {
            simulatedFullscreenExitDurationMs = 600L
        }
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertTrue(router.swapAudienceAndPresenter())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, presenter.placement)
        assertTrue(display1.bounds.contains(presenter.bounds.x + presenter.bounds.width / 2, presenter.bounds.y + presenter.bounds.height / 2))

        assertEquals(WindowPlacement.Fullscreen, story.placement)
        val entered = story.fullscreenEnteredOnBounds!!
        assertTrue(display2.bounds.contains(entered.x + entered.width / 2, entered.y + entered.height / 2))
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun rapidPresentThenSwapNeverIssuesDuplicateFloatingExitAndPreservesExitSettle() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen).apply {
            simulatedFullscreenExitDurationMs = 800L
        }
        val presenter = FakeWindowTarget("Ciacola - Presenter", Rectangle(2200, 140, 1120, 680))
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        // 1. Present Story on Display 2 while Story is still Fullscreen on Display 1.
        assertTrue(router.presentStoryOn(display2))
        scheduler.advanceBy(200L)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(1, story.placementChanges.count { it == WindowPlacement.Floating })

        // 2. Rapidly swap while macOS still reports Story as Fullscreen -> must NOT issue a second Floating toggle!
        assertTrue(router.swapAudienceAndPresenter())
        assertEquals(
            1,
            story.placementChanges.count { it == WindowPlacement.Floating },
            "In-flight fullscreen exit must not issue a second toggleFullScreen:",
        )
        assertTrue(story.setBoundsCalls.isEmpty())

        // 3. Also test a call arriving during the 120ms post-exit settle window -> preserves remaining settle!
        scheduler.advanceBy(600L) // t = 800ms: exit just finished, post-exit settle starts (until 920ms).
        assertEquals(WindowPlacement.Floating, story.placement)
        assertTrue(story.setBoundsCalls.isEmpty())

        scheduler.advanceBy(40L) // t = 840ms: 80ms of post-exit settle still remaining.
        assertTrue(router.presentStoryOn(display2))
        assertTrue(story.setBoundsCalls.isEmpty(), "Call during postExitSettleMs must honor remaining settle")

        scheduler.advanceBy(79L)
        assertTrue(story.setBoundsCalls.isEmpty())
        scheduler.advanceBy(1L) // t = 920ms
        assertEquals(1, story.setBoundsCalls.size)

        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        val entered = story.fullscreenEnteredOnBounds!!
        assertTrue(display2.bounds.contains(entered.x + entered.width / 2, entered.y + entered.height / 2))
        assertEquals(1, story.placementChanges.count { it == WindowPlacement.Floating })
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun rapidRepeatedSwapCancelsPriorTransitionAndStillRespectsOngoingFullscreenExit() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display2.bounds, WindowPlacement.Fullscreen).apply {
            simulatedFullscreenExitDurationMs = 800L
        }
        val presenter = FakeWindowTarget("Ciacola - Presenter", Rectangle(200, 140, 1120, 680))
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertTrue(router.swapAudienceAndPresenter())
        scheduler.advanceBy(200L)
        assertTrue(story.setBoundsCalls.isEmpty())

        // Second swap while Story is still exiting fullscreen on Display 2: swaps them back!
        assertTrue(router.swapAudienceAndPresenter())
        assertTrue(display1.bounds.contains(presenter.bounds.x + presenter.bounds.width / 2, presenter.bounds.y + presenter.bounds.height / 2))
        assertTrue(story.setBoundsCalls.isEmpty(), "Cancelled transition must keep waiting for ongoing exit")
        assertEquals(1, story.placementChanges.count { it == WindowPlacement.Floating })

        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        val entered = story.fullscreenEnteredOnBounds!!
        assertTrue(display2.bounds.contains(entered.x + entered.width / 2, entered.y + entered.height / 2))
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun presentStoryOnTheWindowsOwnScreenEntersFullscreenWithoutMovingIt() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))

        assertTrue(story.setBoundsCalls.isEmpty(), "The window must not jump before going full screen")
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(Rectangle(100, 80, 1280, 720), story.fullscreenEnteredOnBounds)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun maximizedWindowUnmaximizesBeforeRelocatingAcrossDisplays() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Maximized)
        val presenter = FakeWindowTarget("Ciacola - Presenter", Rectangle(2200, 140, 1120, 680))
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertTrue(router.swapAudienceAndPresenter())
        assertEquals(WindowPlacement.Floating, story.placement)
        // Waits postExitSettleMs (120ms) on macOS before relocating from Maximized.
        assertTrue(story.setBoundsCalls.isEmpty())

        scheduler.advanceBy(120L)
        assertEquals(1, story.setBoundsCalls.size)
        assertEquals(WindowPlacement.Floating, story.placement)
        assertTrue(display2.bounds.contains(story.bounds.x + story.bounds.width / 2, story.bounds.y + story.bounds.height / 2))
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun relocateRetryReappliesBoundsWhenFirstSetBoundsMissesTargetDisplay() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720)).apply {
            clampSetBoundsCount = 1
        }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        // First setBounds was ignored/clamped -> still on display1 after initial settle.
        assertTrue(display1.bounds.contains(story.bounds.x + story.bounds.width / 2, story.bounds.y + story.bounds.height / 2))

        scheduler.advanceBy(150L)
        // Retried once and scheduled another 150ms settle before Fullscreen.
        assertEquals(2, story.setBoundsCalls.size)
        assertEquals(WindowPlacement.Floating, story.placement)
        assertTrue(display2.bounds.contains(story.bounds.x + story.bounds.width / 2, story.bounds.y + story.bounds.height / 2))

        scheduler.advanceBy(150L)
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun windowHiddenMidTransitionCancelsTimersWithoutMutatingWindow() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen).apply {
            simulatedFullscreenExitDurationMs = 800L
        }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.advanceBy(120L)
        story.isShowing = false
        story.isDisplayable = false

        scheduler.drain()
        assertTrue(story.setBoundsCalls.isEmpty())
        assertEquals(listOf(WindowPlacement.Floating), story.placementChanges)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun exitPollingIsBoundedWhenBoundsNeverShrinkAndAbortsIfStillFullscreen() {
        // Case 1: Pre-fullscreen floating size filled display1, but placement became Floating -> relocates at timeout.
        val scheduler1 = VirtualTransitionScheduler()
        val fillingFloatingStory = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen).apply {
            keepPlacementFullscreenDuringExit = false
            simulatedFullscreenExitDurationMs = 40L
            setFloatingRestoreBounds(display1.bounds)
        }
        val router1 = createRouter(listOf(fillingFloatingStory), scheduler = scheduler1)

        assertTrue(router1.presentStoryOn(display2))
        scheduler1.advanceBy(1_960L)
        assertTrue(fillingFloatingStory.setBoundsCalls.isEmpty())

        scheduler1.drain()
        assertEquals(1, fillingFloatingStory.setBoundsCalls.size)
        assertEquals(WindowPlacement.Fullscreen, fillingFloatingStory.placement)
        assertTrue(display2.bounds.contains(fillingFloatingStory.fullscreenEnteredOnBounds!!.x + fillingFloatingStory.fullscreenEnteredOnBounds!!.width / 2, fillingFloatingStory.fullscreenEnteredOnBounds!!.y + fillingFloatingStory.fullscreenEnteredOnBounds!!.height / 2))
        assertEquals(0, scheduler1.activeTaskCount)

        // Case 2: Window refuses to exit Fullscreen past exitTimeoutMs -> aborts cleanly without setBounds.
        val scheduler2 = VirtualTransitionScheduler()
        val stuckStory = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen).apply {
            simulatedFullscreenExitDurationMs = 10_000L
        }
        val router2 = createRouter(listOf(stuckStory), scheduler = scheduler2)

        assertTrue(router2.presentStoryOn(display2))
        scheduler2.advanceBy(2_500L)
        assertTrue(stuckStory.setBoundsCalls.isEmpty())
        assertEquals(WindowPlacement.Fullscreen, stuckStory.placement)
        assertEquals(0, scheduler2.activeTaskCount)
    }

    @Test
    fun relocateCenteredClampsOversizedWindowAndSupportsNegativeOriginDisplays() {
        val scheduler = VirtualTransitionScheduler()
        val leftScreen = DisplayScreenInfo("left", "Left (1440×900)", Rectangle(-1440, -100, 1440, 900), false)
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 100, 1800, 1100), WindowPlacement.Floating)
        val router = createRouter(listOf(story), screens = listOf(display1, leftScreen), scheduler = scheduler)

        assertTrue(router.presentStoryOn(leftScreen))
        assertEquals(Rectangle(-1440, -100, 1440, 900), story.bounds)

        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun presentStoryOnSameFullscreenDisplayIsNoOpAndGuardChecksReturnFalse() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen)
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertTrue(story.placementChanges.isEmpty())
        assertEquals(0, scheduler.activeTaskCount)

        assertFalse(router.swapAudienceAndPresenter())

        val noWindowsRouter = createRouter(emptyList(), screens = listOf(display1, display2), scheduler = scheduler)
        assertFalse(noWindowsRouter.presentStoryOn(display1))
        assertFalse(noWindowsRouter.swapAudienceAndPresenter())
    }

    @Test
    fun swapOnSameDisplayMovesStoryToSecondaryAndKeepsFloatingWhenStoryWasFloating() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 100, 1200, 700), WindowPlacement.Floating)
        val presenter = FakeWindowTarget("Ciacola - Presenter", Rectangle(200, 150, 1120, 680), WindowPlacement.Floating)
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertTrue(router.swapAudienceAndPresenter())
        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(WindowPlacement.Floating, presenter.placement)
        assertTrue(display1.bounds.contains(presenter.bounds.x + presenter.bounds.width / 2, presenter.bounds.y + presenter.bounds.height / 2))
        assertTrue(display2.bounds.contains(story.bounds.x + story.bounds.width / 2, story.bounds.y + story.bounds.height / 2))
    }

    @Test
    fun placePresenterOnWaitsForThePresenterWindowToOpenThenMovesItWithoutFullscreen() {
        val scheduler = VirtualTransitionScheduler()
        val presenter = FakeWindowTarget(
            title = "Talk - Presenter",
            initialBounds = Rectangle(200, 140, 1120, 680),
            minimumSize = Dimension(760, 500),
        ).apply { isShowing = false }
        val router = createRouter(listOf(presenter), scheduler = scheduler)

        assertTrue(router.placePresenterOn(display1))
        assertTrue(presenter.setBoundsCalls.isEmpty(), "The presenter window has not opened yet")

        presenter.isShowing = true
        scheduler.drain()

        val bounds = presenter.bounds
        assertTrue(display1.bounds.contains(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2))
        assertEquals(WindowPlacement.Floating, presenter.placement)
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun placePresenterOnGivesUpWhenThePresenterWindowNeverOpens() {
        val scheduler = VirtualTransitionScheduler()
        val router = createRouter(emptyList(), scheduler = scheduler)

        assertTrue(router.placePresenterOn(display1))
        scheduler.drain()

        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun swapSlidesDestinationIsThePresenterScreen() {
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen)
        val presenter = FakeWindowTarget("Talk - Presenter", Rectangle(2200, 200, 1120, 680))

        assertEquals("d2", createRouter(listOf(story, presenter)).swapSlidesDestinationId())
        assertEquals(null, createRouter(listOf(presenter)).swapSlidesDestinationId())
        assertEquals(null, createRouter(listOf(story, presenter), screens = listOf(display1)).swapSlidesDestinationId())
    }

    @Test
    fun swapSlidesDestinationIsAnotherScreenWhenBothWindowsShareOne() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display2.bounds, WindowPlacement.Fullscreen)
        val presenter = FakeWindowTarget("Talk - Presenter", Rectangle(2200, 200, 1120, 680))
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertEquals("d1", router.swapSlidesDestinationId())

        assertTrue(router.swapAudienceAndPresenter())
        scheduler.drain()
        val entered = story.fullscreenEnteredOnBounds!!
        assertTrue(display1.bounds.contains(entered.x + entered.width / 2, entered.y + entered.height / 2))
    }

    @Test
    fun exitStoryFullscreenLeavesFullscreenAndCancelsAPendingTransition() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()
        assertEquals(WindowPlacement.Floating, story.placement, "A pending full screen must not land after exiting")

        val fullscreenStory = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen)
        assertTrue(createRouter(listOf(fullscreenStory)).exitStoryFullscreen())
        assertEquals(WindowPlacement.Floating, fullscreenStory.placement)
        assertFalse(createRouter(emptyList()).exitStoryFullscreen())
    }

    @Test
    fun exitStoryFullscreenPutsBackTheWindowSizeFromBeforePresenting() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        story.nowMsProvider = { scheduler.nowMs }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)

        // macOS can leave the window at the screen's size when it leaves full screen.
        story.setFloatingRestoreBounds(display1.bounds)
        story.simulatedFullscreenExitDurationMs = 800L
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(100, 80, 1280, 720), story.bounds, "The window gets back its size and place from before")
    }

    @Test
    fun exitStoryFullscreenUnMaximizesTheWindowAndPutsBackItsSize() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        story.nowMsProvider = { scheduler.nowMs }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        assertTrue(router.exitStoryFullscreen())
        // macOS can end the full screen exit with the window maximized to the screen.
        story.placement = WindowPlacement.Maximized
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(100, 80, 1280, 720), story.bounds)
    }

    @Test
    fun exitStoryFullscreenKeepsRestoringUntilASlowNativeExitEnds() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        story.nowMsProvider = { scheduler.nowMs }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()

        // Compose reports Floating at once, Cocoa ignores setBounds for 1.5 s, then leaves the window
        // at the screen's size.
        story.setFloatingRestoreBounds(display1.bounds)
        story.keepPlacementFullscreenDuringExit = false
        story.simulatedFullscreenExitDurationMs = 1_500L
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(100, 80, 1280, 720), story.bounds, "The restore outlasts a slow exit animation")
    }

    @Test
    fun presentingAgainOnTheSameScreenDuringARestoreKeepsTheOriginalBounds() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        // macOS ends the exit with a screen-sized window; the restore then waits for it to settle.
        story.setFloatingRestoreBounds(display1.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(200L)

        // Presenting again goes full screen in place; the pending restore must not time out and
        // drop the bounds saved before the first Present.
        assertTrue(router.presentStoryOn(display1))
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        scheduler.drain()

        story.setFloatingRestoreBounds(display1.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(100, 80, 1280, 720), story.bounds)
    }

    @Test
    fun presentingAgainBeforeTheRestoreEndsKeepsTheOriginalBounds() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        story.nowMsProvider = { scheduler.nowMs }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.setFloatingRestoreBounds(display1.bounds)
        story.keepPlacementFullscreenDuringExit = false
        story.simulatedFullscreenExitDurationMs = 1_500L
        assertTrue(router.exitStoryFullscreen())

        // Present again while the exit still runs and the window is still screen-sized.
        scheduler.advanceBy(1_000L)
        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.setFloatingRestoreBounds(display1.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(100, 80, 1280, 720), story.bounds, "The second exit restores the first saved bounds")
    }

    @Test
    fun presentingAfterTheWindowLeftFullscreenAnotherWayAndMovedRestoresTheNewBounds() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        // Presenter > Present on Display, then Easel > Fullscreen: the router does not see the exit.
        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.placement = WindowPlacement.Floating
        scheduler.advanceBy(10_000L)
        story.setBounds(400, 200, 1000, 600)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.setFloatingRestoreBounds(display1.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(400, 200, 1000, 600), story.bounds)
    }

    @Test
    fun presentingAgainFromAScreenSizedFloatingWindowKeepsTheOriginalBounds() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.setFloatingRestoreBounds(display1.bounds)
        story.placement = WindowPlacement.Floating
        scheduler.advanceBy(10_000L)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.setFloatingRestoreBounds(display1.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(Rectangle(100, 80, 1280, 720), story.bounds)
    }

    @Test
    fun exitStoryFullscreenPutsTheWindowOnAConnectedScreenWhenItsScreenWasUnplugged() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(2100, 100, 1280, 720))
        story.nowMsProvider = { scheduler.nowMs }
        var screens = listOf(display1, display2)
        val router = AwtDisplayRouter(
            targetLister = { listOf(story) },
            screensProvider = { screens },
            scheduler = scheduler,
            clockMillis = { scheduler.nowMs },
            isMacOs = true,
        )

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)

        // The external screen is unplugged while presenting: macOS moves the window to the laptop.
        screens = listOf(display1)
        story.setFloatingRestoreBounds(display1.bounds)
        story.simulatedFullscreenExitDurationMs = 800L
        story.placement = WindowPlacement.Floating
        scheduler.drain()
        story.placement = WindowPlacement.Fullscreen

        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(
            Rectangle(320, 180, 1280, 720),
            story.bounds,
            "The window keeps its size but lands on a connected screen, not where the unplugged one was",
        )
    }

    @Test
    fun boundsOnConnectedScreensKeepsBoundsWhoseTitleBarIsOnAScreen() {
        val screens = listOf(display1.bounds, display2.bounds)
        val onSecond = Rectangle(2100, 100, 1280, 720)
        assertEquals(onSecond, AwtDisplayRouter.boundsOnConnectedScreens(onSecond, screens, display1.bounds))

        // Straddling both screens, or hanging off the bottom, is fine: the title bar is visible.
        val straddling = Rectangle(1500, 100, 1280, 720)
        assertEquals(straddling, AwtDisplayRouter.boundsOnConnectedScreens(straddling, screens, display1.bounds))
        val hangingOffTheBottom = Rectangle(100, 900, 1280, 720)
        assertEquals(
            hangingOffTheBottom,
            AwtDisplayRouter.boundsOnConnectedScreens(hangingOffTheBottom, screens, display1.bounds),
        )
    }

    @Test
    fun boundsOnConnectedScreensMovesBoundsOffEveryScreenOntoTheFallbackAndShrinksThem() {
        val laptopOnly = listOf(display1.bounds)
        // Left on an unplugged screen to the right.
        assertEquals(
            Rectangle(320, 180, 1280, 720),
            AwtDisplayRouter.boundsOnConnectedScreens(Rectangle(2100, 100, 1280, 720), laptopOnly, display1.bounds),
        )
        // Only the bottom of the window is on a screen: its title bar is above the top edge.
        assertEquals(
            Rectangle(320, 180, 1280, 720),
            AwtDisplayRouter.boundsOnConnectedScreens(Rectangle(100, -700, 1280, 720), laptopOnly, display1.bounds),
        )
        // Bigger than the screen that is left: it shrinks to fit.
        assertEquals(
            Rectangle(0, 0, 1920, 1080),
            AwtDisplayRouter.boundsOnConnectedScreens(Rectangle(2000, 0, 2560, 1440), laptopOnly, display1.bounds),
        )
        // A screen with a negative origin (to the left of the primary one).
        val leftScreen = Rectangle(-1440, 0, 1440, 900)
        assertEquals(
            Rectangle(-1360, 90, 1280, 720),
            AwtDisplayRouter.boundsOnConnectedScreens(Rectangle(5000, 100, 1280, 720), listOf(leftScreen), leftScreen),
        )
        // No screen to put it on: unchanged.
        val lost = Rectangle(5000, 100, 1280, 720)
        assertEquals(lost, AwtDisplayRouter.boundsOnConnectedScreens(lost, emptyList(), null))
    }

    /** A window maximized on [display1] that un-maximizes to 200,150 1000x600. */
    private fun maximizedStory() =
        FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Maximized).apply {
            setFloatingRestoreBounds(Rectangle(200, 150, 1000, 600))
            maximizesOn = listOf(display1.bounds, display2.bounds)
        }

    private fun assertMaximizedOnDisplay1(story: FakeWindowTarget, floating: Rectangle = Rectangle(200, 150, 1000, 600)) {
        assertEquals(WindowPlacement.Maximized, story.placement)
        assertEquals(display1.bounds, story.bounds)
        story.placement = WindowPlacement.Floating
        assertEquals(floating, story.bounds, "Un-maximizing gives the size from before the show")
    }

    @Test
    fun aMaximizedWindowComesBackMaximizedOnItsScreenAfterAShowOnAnotherScreen() {
        val scheduler = VirtualTransitionScheduler()
        val story = maximizedStory()
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)

        story.simulatedFullscreenExitDurationMs = 800L
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(790L)
        assertEquals(1, story.setBoundsCalls.size, "Only the move to the audience's screen: the exit still animates")
        scheduler.drain()

        assertMaximizedOnDisplay1(story)
        assertEquals(2, story.setBoundsCalls.size, "The window moves back once")
        assertEquals(0, scheduler.activeTaskCount)
    }

    @Test
    fun aMaximizedWindowKeepsItsFloatingBoundsWithoutTheMacOsAnimations() {
        val scheduler = VirtualTransitionScheduler()
        val smaller = DisplayScreenInfo("d2", "Display 2 (900×500)", Rectangle(1920, 0, 900, 500), false)
        val story = maximizedStory().apply { maximizesOn = listOf(display1.bounds, smaller.bounds) }
        val router = createRouter(listOf(story), screens = listOf(display1, smaller), scheduler = scheduler, isMacOs = false)

        assertTrue(router.presentStoryOn(smaller))
        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertMaximizedOnDisplay1(story)
    }

    @Test
    fun aMaximizedWindowComesBackMaximizedWithOneScreen() {
        val scheduler = VirtualTransitionScheduler()
        val story = maximizedStory()
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertTrue(story.setBoundsCalls.isEmpty(), "Nothing moves the window on its own screen")
        assertMaximizedOnDisplay1(story)
    }

    @Test
    fun aMaximizedWindowThatMacOsLeavesMaximizedElsewhereGoesBackToItsScreen() {
        val scheduler = VirtualTransitionScheduler()
        val story = maximizedStory()
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        assertTrue(router.exitStoryFullscreen())
        story.placement = WindowPlacement.Maximized
        assertEquals(display2.bounds, story.bounds)
        scheduler.drain()

        assertMaximizedOnDisplay1(story)
    }

    @Test
    fun presentingAgainDuringTheRestoreOfAMaximizedWindowStillEndsMaximized() {
        // Before the restore acts, after the window moved back, and after it is maximized but not yet checked.
        for (againAfterMs in listOf(300L, 700L, 1_000L)) {
            val scheduler = VirtualTransitionScheduler()
            val story = maximizedStory()
            val router = createRouter(listOf(story), scheduler = scheduler)

            assertTrue(router.presentStoryOn(display2))
            scheduler.drain()
            assertTrue(router.exitStoryFullscreen())
            scheduler.advanceBy(againAfterMs)

            assertTrue(router.presentStoryOn(display2))
            scheduler.drain()
            assertEquals(WindowPlacement.Fullscreen, story.placement)
            assertTrue(router.exitStoryFullscreen())
            scheduler.drain()

            assertMaximizedOnDisplay1(story)
        }
    }

    @Test
    fun aMaximizedWindowComesBackMaximizedAfterTheScreensWereSwappedDuringTheShow() {
        val scheduler = VirtualTransitionScheduler()
        val story = maximizedStory()
        val presenter = FakeWindowTarget("Talk - Presenter", Rectangle(300, 140, 1120, 680))
        val router = createRouter(listOf(story, presenter), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        assertTrue(router.swapAudienceAndPresenter())
        scheduler.drain()
        assertTrue(display1.bounds.contains(story.fullscreenEnteredOnBounds!!))
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertMaximizedOnDisplay1(story)
    }

    @Test
    fun aMaximizedWindowIsMaximizedOnTheScreenThatIsLeftWhenItsOwnWasUnplugged() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display2.bounds, WindowPlacement.Maximized).apply {
            setFloatingRestoreBounds(Rectangle(2100, 100, 2200, 700))
            maximizesOn = listOf(display1.bounds)
            nowMsProvider = { scheduler.nowMs }
        }
        var screens = listOf(display1, display2)
        val router = AwtDisplayRouter(
            targetLister = { listOf(story) },
            screensProvider = { screens },
            scheduler = scheduler,
            clockMillis = { scheduler.nowMs },
            isMacOs = true,
        )

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        screens = listOf(display1)
        story.setFloatingRestoreBounds(display1.bounds)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertMaximizedOnDisplay1(story, floating = Rectangle(0, 190, 1920, 700))
    }

    @Test
    fun aWindowMaximizedAfterLeavingFullscreenAnotherWayComesBackMaximized() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", Rectangle(100, 80, 1280, 720))
        story.maximizesOn = listOf(display1.bounds)
        val router = createRouter(listOf(story), screens = listOf(display1), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        story.setFloatingRestoreBounds(Rectangle(100, 80, 1280, 720))
        story.placement = WindowPlacement.Floating
        scheduler.advanceBy(10_000L)
        story.placement = WindowPlacement.Maximized

        assertTrue(router.presentStoryOn(display1))
        scheduler.drain()
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertMaximizedOnDisplay1(story, floating = Rectangle(100, 80, 1280, 720))
    }

    @Test
    fun theRestoreOfAMaximizedWindowStopsAtTheTimeout() {
        val scheduler = VirtualTransitionScheduler()
        val story = maximizedStory()
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        story.clampSetBoundsCount = Int.MAX_VALUE
        assertTrue(router.exitStoryFullscreen())
        scheduler.advanceBy(3_000L)

        assertEquals(0, scheduler.activeTaskCount)
        assertEquals(WindowPlacement.Floating, story.placement, "It is never maximized on the audience's screen")
    }

    @Test
    fun aWindowLargerThanTheScreenThatIsLeftShrinksToIt() {
        val laptop = Rectangle(0, 0, 1512, 982)
        assertEquals(
            Rectangle(0, 0, 1512, 982),
            AwtDisplayRouter.boundsOnConnectedScreens(Rectangle(100, 60, 2400, 1300), listOf(laptop), laptop),
        )
        assertEquals(
            Rectangle(0, 60, 1512, 800),
            AwtDisplayRouter.boundsOnConnectedScreens(Rectangle(100, 60, 2400, 800), listOf(laptop), laptop),
            "A side that fits keeps its size",
        )
    }

    @Test
    fun aWindowThatSpansTwoConnectedScreensKeepsItsBounds() {
        val spanning = Rectangle(200, 40, 3400, 900)
        assertEquals(
            spanning,
            AwtDisplayRouter.boundsOnConnectedScreens(spanning, listOf(display1.bounds, display2.bounds), display1.bounds),
        )
    }

    @Test
    fun aWindowLargerThanItsScreenGoesBackExactlyWhenTheScreensAreTheSame() {
        val scheduler = VirtualTransitionScheduler()
        val larger = Rectangle(100, 60, 2400, 1300)
        val story = FakeWindowTarget("Talk - Story", larger)
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(larger, story.bounds)
    }

    @Test
    fun aShowOnAnotherScreenFromTheAuthorsOwnFullscreenPutsTheWindowBack() {
        val scheduler = VirtualTransitionScheduler()
        val story = FakeWindowTarget("Talk - Story", display1.bounds, WindowPlacement.Fullscreen).apply {
            setFloatingRestoreBounds(Rectangle(200, 150, 1000, 600))
            simulatedFullscreenExitDurationMs = 800L
        }
        val router = createRouter(listOf(story), scheduler = scheduler)

        assertTrue(router.presentStoryOn(display2))
        scheduler.drain()
        assertEquals(WindowPlacement.Fullscreen, story.placement)
        assertTrue(router.exitStoryFullscreen())
        scheduler.drain()

        assertEquals(WindowPlacement.Floating, story.placement)
        assertEquals(Rectangle(200, 150, 1000, 600), story.bounds)
    }
}
