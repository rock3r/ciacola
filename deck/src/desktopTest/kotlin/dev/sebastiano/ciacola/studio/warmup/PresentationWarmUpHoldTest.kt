package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.easel.Animatic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A hold must stop every hidden renderer, not only the steps through segments. The stand-in below
 * runs its own frame loop, like the particles canvas does: it simulates on every frame and does not
 * look at the warm-up state.
 */
@OptIn(ExperimentalTestApi::class)
class PresentationWarmUpHoldTest {

    private val states = listOf(
        Animatic.StateDescriptor(0, 0, 0, isBoundaryStart = false, isBoundaryEnd = false),
        Animatic.StateDescriptor(1, 0, 1, isBoundaryStart = false, isBoundaryEnd = true),
        Animatic.StateDescriptor(2, 1, 0, isBoundaryStart = true, isBoundaryEnd = false),
    )

    private class FrameLoopRenderer {
        var frames = 0
        var mounted = false
    }

    @Composable
    private fun SelfClockedRenderer(renderer: FrameLoopRenderer) {
        DisposableEffect(Unit) {
            renderer.mounted = true
            onDispose { renderer.mounted = false }
        }
        LaunchedEffect(Unit) {
            while (true) withFrameNanos { renderer.frames++ }
        }
    }

    @Test
    fun aHoldStopsEveryHiddenFrameLoopAndTheWarmUpGoesOnAfterIt() = runComposeUiTest {
        val controller = PresentationWarmUpController()
        controller.schedule(PresentationWarmUpPlanner.plan(states, sceneKey = { "slide-$it" }))
        val total = controller.pending.size
        assertTrue(total >= 2, "the plan has units to draw")
        val renderer = FrameLoopRenderer()
        mainClock.autoAdvance = false

        setContent {
            WarmUpContentWhileRunning(controller) { SelfClockedRenderer(renderer) }
            // The same shape as the runner: wait for the work to be allowed, then draw one unit.
            LaunchedEffect(controller) {
                while (controller.awaitCanRun()) {
                    val unit = controller.nextUnit ?: break
                    withFrameNanos { }
                    if (controller.canRun) controller.completeUnit(unit, 1L)
                }
            }
        }
        runOnIdle { controller.heldByActivity = true }
        repeat(3) { mainClock.advanceTimeByFrame() }

        assertTrue(!renderer.mounted, "a hold removes the hidden renderers")
        val heldFrames = renderer.frames
        val heldPending = controller.pending.size
        repeat(30) { mainClock.advanceTimeByFrame() }
        assertEquals(heldFrames, renderer.frames, "no renderer frame runs while held")
        assertEquals(heldPending, controller.pending.size, "no unit is drawn while held")

        runOnIdle { controller.togglePause() }
        runOnIdle { controller.heldByActivity = false }
        repeat(30) { mainClock.advanceTimeByFrame() }
        assertTrue(!renderer.mounted, "Pause holds the renderers too")
        assertEquals(heldFrames, renderer.frames, "no renderer frame runs while paused")

        runOnIdle { controller.togglePause() }
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        assertTrue(renderer.mounted || controller.phase == WarmUpPhase.Ready, "the renderers come back")
        repeat(total * 3 + 3) { mainClock.advanceTimeByFrame() }
        assertEquals(WarmUpPhase.Ready, controller.phase, "the warm-up goes on and finishes after the hold")
        assertTrue(renderer.frames > heldFrames, "the renderers ran again after the hold")

        assertTrue(!renderer.mounted, "a finished warm-up removes the hidden renderers")
        val doneFrames = renderer.frames
        repeat(30) { mainClock.advanceTimeByFrame() }
        assertEquals(doneFrames, renderer.frames, "no renderer frame runs once the warm-up is done")
    }
}
