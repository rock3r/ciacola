package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class AnimaticScrubThenAdvanceTest {

    private val deck = Storyboard.build(title = "ScrubThenAdvance") {
        scene(frames = listOf(0, 1, 2)) {
            // Every beat moves something, so each segment has a real duration to scrub into.
            val x by transition.animateFloat(transitionSpec = { tween(300) }, label = "x") { frame ->
                when (frame) {
                    is Frame.Value -> frame.value.toFloat()
                    else -> 0f
                }
            }
            Text("Scene 0 x=$x")
        }
        scene(frames = listOf(0, 1)) { Text("Scene 1") }
    }

    private fun ComposeUiTest.awaitJobs(vararg jobs: Job, stepMs: Long = 300L, maxSteps: Int = 20) {
        waitForIdle()
        var steps = 0
        while (jobs.any { !it.isCompleted } && steps < maxSteps) {
            if (steps == 0) {
                mainClock.advanceTimeByFrame()
            } else {
                mainClock.advanceTimeBy(stepMs)
            }
            waitForIdle()
            steps++
        }
        assertTrue(jobs.all { it.isCompleted }, "Expected jobs to complete within $maxSteps steps")
    }

    private fun scrubThenPress(fromStateIndex: Int, fraction: Float, direction: AdvanceDirection): Storyboard.Index {
        var result: Storyboard.Index? = null
        runComposeUiTest {
            lateinit var animatic: Animatic
            lateinit var scope: CoroutineScope
            setContent {
                scope = rememberCoroutineScope()
                Box(Modifier.size(200.dp, 120.dp)) {
                    animatic = rememberAnimatic(storyboard = { deck })
                    Easel(animatic)
                }
            }
            waitForIdle()
            lateinit var seekJob: Job
            runOnIdle { seekJob = scope.launch { animatic.seekToSegment(fromStateIndex, fraction) } }
            awaitJobs(seekJob)
            lateinit var advanceJob: Job
            runOnIdle { advanceJob = scope.launch { animatic.advance(direction) } }
            awaitJobs(advanceJob)
            runOnIdle { result = animatic.currentIndex }
        }
        return checkNotNull(result)
    }

    @Test
    fun rightAfterScrubbingIntoATransitionFinishesThatTransitionInsteadOfSkippingItsBeat() {
        // Paused halfway between S1:B1 and S1:B2 (the timeline scrub position), Right must land on
        // B2, the beat the stage is animating into, not jump ahead to B3.
        assertEquals(Storyboard.Index(0, 1), scrubThenPress(0, 0.5f, AdvanceDirection.Forward))
        assertEquals(Storyboard.Index(0, 2), scrubThenPress(1, 0.5f, AdvanceDirection.Forward))
    }

    @Test
    fun leftAfterScrubbingIntoATransitionRewindsToItsStartingBeat() {
        assertEquals(Storyboard.Index(0, 0), scrubThenPress(0, 0.5f, AdvanceDirection.Backward))
        assertEquals(Storyboard.Index(0, 1), scrubThenPress(1, 0.5f, AdvanceDirection.Backward))
    }

    @Test
    fun rebuildingStoryboardWhileScrubbedMidTransitionRetainsSegmentAndFraction() = runComposeUiTest {
        mainClock.autoAdvance = false
        var version by androidx.compose.runtime.mutableIntStateOf(0)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            val currentDeck = androidx.compose.runtime.remember(version) {
                Storyboard.build(title = "ScrubRebuild-$version") {
                    scene(frames = listOf(0, 1, 2)) {
                        val x by transition.animateFloat(transitionSpec = { tween(300 + version * 50) }, label = "x") { frame ->
                            when (frame) {
                                is Frame.Value -> frame.value.toFloat()
                                else -> 0f
                            }
                        }
                        Text("Scene 0 v=$version x=$x")
                    }
                    scene(frames = listOf(0, 1)) { Text("Scene 1 v=$version") }
                }
            }
            Box(Modifier.size(200.dp, 120.dp)) {
                animatic = rememberAnimatic(storyboard = { currentDeck })
                Easel(animatic)
            }
        }
        mainClock.advanceTimeBy(50)
        lateinit var seekJob: Job
        runOnIdle { seekJob = scope.launch { animatic.seekToSegment(0, 0.5f) } }
        awaitJobs(seekJob)
        runOnIdle {
            assertEquals(0, animatic.activeFromStateIndex)
            assertEquals(1, animatic.activeToStateIndex)
            kotlin.test.assertTrue(kotlin.math.abs(animatic.activeFraction - 0.5f) < 0.05f)
        }

        // Simulate an Inspector parameter edit or theme switch that rebuilds the Storyboard.
        runOnIdle { version = 1 }
        mainClock.advanceTimeBy(120)
        runOnIdle {
            assertEquals(0, animatic.activeFromStateIndex, "Segment fromState must be retained across Storyboard rebuild")
            assertEquals(1, animatic.activeToStateIndex, "Segment toState must be retained across Storyboard rebuild")
            kotlin.test.assertTrue(
                kotlin.math.abs(animatic.activeFraction - 0.5f) < 0.05f,
                "Scrubbed fraction must be retained across Storyboard rebuild, got ${animatic.activeFraction}",
            )
        }
    }

    @Test
    fun rebuildingStoryboardMidAdvanceLandsOnTargetIndexInsteadOfSnappingBack() = runComposeUiTest {
        mainClock.autoAdvance = false
        var version by androidx.compose.runtime.mutableIntStateOf(0)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            val currentDeck = androidx.compose.runtime.remember(version) {
                Storyboard.build(title = "AdvanceRebuild-$version") {
                    scene(frames = listOf(0, 1, 2)) {
                        val x by transition.animateFloat(transitionSpec = { tween(400) }, label = "x") { frame ->
                            when (frame) {
                                is Frame.Value -> frame.value.toFloat()
                                else -> 0f
                            }
                        }
                        Text("Scene 0 v=$version x=$x")
                    }
                }
            }
            Box(Modifier.size(200.dp, 120.dp)) {
                animatic = rememberAnimatic(storyboard = { currentDeck })
                Easel(animatic)
            }
        }
        mainClock.advanceTimeBy(50)
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        mainClock.advanceTimeBy(150) // mid-transition towards (0, 1)
        runOnIdle { assertEquals(Storyboard.Index(0, 1), animatic.targetIndex) }

        // Rebuild Storyboard mid-advance (e.g. switching theme while a transition is playing).
        runOnIdle { version = 1 }
        mainClock.advanceTimeBy(50)
        runOnIdle {
            assertEquals(
                Storyboard.Index(0, 1),
                animatic.currentIndex,
                "Rebuilding Storyboard mid-advance must preserve targetIndex instead of snapping back to (0, 0)",
            )
        }
    }

    @Test
    fun rapidDoubleBackwardPressMidForwardTransitionReversesCleanlyWithoutThrowing() = runComposeUiTest {
        mainClock.autoAdvance = false
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            Box(Modifier.size(200.dp, 120.dp)) {
                animatic = rememberAnimatic(storyboard = { deck })
                Easel(animatic)
            }
        }
        mainClock.advanceTimeBy(50)
        var thrown: Throwable? = null

        // 1. Jump to (0, 1), press Right (starts 0,1 -> 0,2, 300ms), then after 160ms press Left #1
        // (starts reversing toward 0,1), and 50ms later (while the reversal is still in flight!)
        // press Left #2 (F-qa-stage-028).
        lateinit var jumpJob: Job
        runOnIdle { jumpJob = scope.launch { animatic.jumpTo(Storyboard.Index(0, 1)) } }
        awaitJobs(jumpJob)
        lateinit var fwd1: Job
        lateinit var back1a: Job
        lateinit var back1b: Job
        runOnIdle {
            fwd1 = scope.launch {
                runCatching { animatic.advance(AdvanceDirection.Forward) }.onFailure { thrown = it }
            }
        }
        mainClock.advanceTimeBy(160)
        runOnIdle {
            back1a = scope.launch {
                runCatching { animatic.advance(AdvanceDirection.Backward) }.onFailure { thrown = it }
            }
        }
        mainClock.advanceTimeBy(50)
        runOnIdle {
            back1b = scope.launch {
                runCatching { animatic.advance(AdvanceDirection.Backward) }.onFailure { thrown = it }
            }
        }
        awaitJobs(fwd1, back1a, back1b)
        runOnIdle {
            if (thrown != null) throw AssertionError("Rapid ->, <-, <- must not throw internal error", thrown)
            assertEquals(
                Storyboard.Index(0, 0),
                animatic.currentIndex,
                "Rapid ->, <-, <- from (0, 1) must reverse to (0, 1) then continue back to (0, 0)",
            )
        }

        // 2. From (0, 0), rapid ->, <-, <- must clamp cleanly at (0, 0) without throwing.
        lateinit var fwd2: Job
        lateinit var back2a: Job
        lateinit var back2b: Job
        runOnIdle {
            fwd2 = scope.launch {
                runCatching { animatic.advance(AdvanceDirection.Forward) }.onFailure { thrown = it }
            }
        }
        mainClock.advanceTimeBy(160)
        runOnIdle {
            back2a = scope.launch {
                runCatching { animatic.advance(AdvanceDirection.Backward) }.onFailure { thrown = it }
            }
        }
        mainClock.advanceTimeBy(50)
        runOnIdle {
            back2b = scope.launch {
                runCatching { animatic.advance(AdvanceDirection.Backward) }.onFailure { thrown = it }
            }
        }
        awaitJobs(fwd2, back2a, back2b)
        runOnIdle {
            if (thrown != null) throw AssertionError("Rapid ->, <-, <- at deck start must not throw", thrown)
            assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)
        }
    }

    @Test
    fun restingAtBoundaryStartViaSeekAdvancesIntoFirstBeatInsteadOfSkippingIt() = runComposeUiTest {
        mainClock.autoAdvance = false
        val twoBeatScenes = Storyboard.build(title = "EntranceBoundaryAdvance") {
            scene(frames = listOf(0)) { Text("Scene 0") }
            scene(frames = listOf(0, 1)) {
                val alpha by transition.animateFloat(transitionSpec = { tween(300) }, label = "a") { frame ->
                    when (frame) {
                        is Frame.Value -> 1f
                        else -> 0f
                    }
                }
                Text("Scene 1 a=$alpha")
            }
        }
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            Box(Modifier.size(200.dp, 120.dp)) {
                animatic = rememberAnimatic(storyboard = { twoBeatScenes })
                Easel(animatic)
            }
        }
        mainClock.advanceTimeBy(50)
        val boundaryStartIdx = animatic.stateDescriptors.first { it.isBoundaryStart && it.sceneIndex == 1 }.stateIndex
        lateinit var seekJob: Job
        runOnIdle { seekJob = scope.launch { animatic.seekToSegment(boundaryStartIdx, 0f) } }
        awaitJobs(seekJob)
        runOnIdle {
            assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)
            assertEquals(Storyboard.Index(1, 0), animatic.targetIndex)
        }

        // Advancing forward from a scrubbed rest at Frame.Start must land on Beat 0 (1, 0), NOT Beat 1 (1, 1).
        lateinit var advanceJob: Job
        runOnIdle { advanceJob = scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        awaitJobs(advanceJob)
        runOnIdle {
            assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)
        }
    }

    @Test
    fun doubleForwardPressAtEveryFrameAcrossCrossSceneAdvanceLandsOnNextBeat() = runComposeUiTest {
        mainClock.autoAdvance = false
        val multiBeatDeck = Storyboard.build(title = "InterruptedBoundaryAdvance") {
            scene(frames = listOf(0)) {
                val x by transition.animateFloat(transitionSpec = { tween(160) }, label = "s0") { frame ->
                    when (frame) {
                        is Frame.Value -> 0f
                        else -> 1f
                    }
                }
                Text("Scene 0 x=$x")
            }
            scene(frames = listOf(0, 1)) {
                val x by transition.animateFloat(transitionSpec = { tween(160) }, label = "s1") { frame ->
                    when (frame) {
                        is Frame.Value -> frame.value.toFloat()
                        else -> -1f
                    }
                }
                Text("Scene 1 x=$x")
            }
        }
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            Box(Modifier.size(200.dp, 120.dp)) {
                animatic = rememberAnimatic(storyboard = { multiBeatDeck })
                Easel(animatic)
            }
        }
        mainClock.advanceTimeBy(50)

        // First measure how many frames a clean (0, 0) -> (1, 0) cross-scene advance spans.
        var advanceDone = false
        runOnIdle {
            scope.launch {
                animatic.advance(AdvanceDirection.Forward)
                advanceDone = true
            }
        }
        var baselineFrames = 0
        while (!advanceDone && baselineFrames < 120) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
            baselineFrames++
        }
        assertTrue(baselineFrames >= 3, "Expected multi-frame cross-scene advance, took $baselineFrames")
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)

        // Repeat pressing a second Forward at EVERY frame offset across the entire advance
        // (including Frame.End -> Frame.Start boundaries) and verify it ALWAYS finishes on (1, 1).
        for (interruptFrame in 1 until baselineFrames) {
            lateinit var jumpJob: Job
            runOnIdle { jumpJob = scope.launch { animatic.jumpTo(Storyboard.Index(0, 0)) } }
            awaitJobs(jumpJob)
            assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)

            lateinit var firstJob: Job
            runOnIdle { firstJob = scope.launch { animatic.advance(AdvanceDirection.Forward) } }
            repeat(interruptFrame) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }
            lateinit var secondJob: Job
            runOnIdle { secondJob = scope.launch { animatic.advance(AdvanceDirection.Forward) } }
            awaitJobs(firstJob, secondJob)
            assertEquals(
                Storyboard.Index(1, 1),
                animatic.currentIndex,
                "Second Forward press at frame $interruptFrame/$baselineFrames must finish at (1, 1)",
            )
        }
    }
}
