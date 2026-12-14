package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.presentedLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope

/**
 * The Studio reads the build step it shows in the Design inspector from
 * [Animatic.presentedLocation] in composition. A scrub that moves the playhead forward across the
 * build steps of a slide must move that step forward once per crossing, never back and forth.
 */
@OptIn(ExperimentalTestApi::class)
class ScrubPresentedBuildStepTest {

    @Test
    fun forwardScrubAcrossBuildStepsChangesThePresentedStepOncePerCrossing() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(store = store)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        val composedSteps = ArrayList<Pair<Int, Int>>()

        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            // The same read as the Story window, which hands the result to the Design inspector.
            val location = animatic.presentedLocation()
            SideEffect { if (composedSteps.lastOrNull() != location) composedSteps += location }
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        waitForIdle()

        val snap = controller.snapshot.snapshot
        val crossings = snap.eventBeats.count { it.sceneIndex == 0 && it.frameIndex > 0 }
        assertTrue(crossings >= 2, "The foundation deck's first slide needs at least two build steps")
        // Stop before the slide's exit boundary: only the build steps are under test.
        val slide0Spans = snap.stateSpans.filter { it.sceneIndex == 0 && !it.isBoundary }
        val startMs = slide0Spans.minOf { it.startMs }
        val endMs = slide0Spans.maxOf { it.startMs + it.durationMs } - 1

        runOnIdle { controller.isScrubbingRuler = true }
        waitForIdle()
        composedSteps.clear()
        composedSteps += animatic.presentedLocation()
        var ms = startMs
        while (ms < endMs) {
            ms = (ms + SCRUB_STEP_MS).coerceAtMost(endMs)
            val target = ms
            runOnIdle { controller.seekToMs(target, isTimelineScrub = true) }
            waitForIdle()
        }
        runOnIdle { controller.isScrubbingRuler = false }
        mainClock.advanceTimeBy(500)
        waitForIdle()

        val steps = composedSteps.map { (scene, beat) ->
            assertEquals(0, scene, "The scrub stays on the first slide: $composedSteps")
            beat
        }
        val changes = steps.zipWithNext().count { (a, b) -> a != b }
        assertEquals((0..crossings).toList(), steps, "Presented build steps while scrubbing forward")
        assertEquals(crossings, changes, "One build step change per crossing: $steps")
    }

    private companion object {
        const val SCRUB_STEP_MS = 16
    }
}
