package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class EaselOverviewSyncTest {
    private val deck = Storyboard.build(title = "OverviewSync") {
        scene(frames = listOf("a", "b")) { Text("Scene 0") }
        scene(frames = listOf("c", "d", "e")) { Text("Scene 1") }
        scene(frames = listOf("f")) { Text("Scene 2") }
    }

    /**
     * A timeline scrub or step while the overview is open moves the animatic without touching the
     * overview's selection; Enter must then keep the scrubbed position instead of jumping back.
     */
    @Test
    fun externalMoveWhileOverviewIsOpenIsTrackedSoEnterKeepsIt() = runComposeUiTest {
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic) { Easel(animatic) }
        }
        waitForIdle()
        fun overviewOpen() = onAllNodesWithText("Scene 2").fetchSemanticsNodes().isNotEmpty()

        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(conditionDescription = "Esc opens the overview", timeoutMillis = 5_000) { overviewOpen() }
        mainClock.advanceTimeBy(1_000)

        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 2)) } }
        waitUntil(conditionDescription = "external move lands", timeoutMillis = 5_000) {
            animatic.currentIndex == Storyboard.Index(1, 2)
        }
        mainClock.advanceTimeBy(500)

        onRoot().performKeyInput { pressKey(Key.Enter) }
        waitUntil(conditionDescription = "Enter closes the overview", timeoutMillis = 5_000) { !overviewOpen() }
        assertEquals(Storyboard.Index(1, 2), animatic.currentIndex, "Enter must not clobber the scrubbed position")
    }

    /** Numpad Enter picks the selected slide like Enter does. */
    @Test
    fun numPadEnterClosesTheOverviewOnTheSelectedSlide() = runComposeUiTest {
        lateinit var animatic: Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic) { Easel(animatic) }
        }
        waitForIdle()
        fun overviewOpen() = onAllNodesWithText("Scene 2").fetchSemanticsNodes().isNotEmpty()

        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(conditionDescription = "Esc opens the overview", timeoutMillis = 5_000) { overviewOpen() }
        mainClock.advanceTimeBy(1_000)

        onRoot().performKeyInput { pressKey(Key.NumPadDirectionRight) }
        mainClock.advanceTimeBy(500)
        onRoot().performKeyInput { pressKey(Key.NumPadEnter) }
        waitUntil(conditionDescription = "numpad Enter closes the overview", timeoutMillis = 5_000) { !overviewOpen() }
        assertEquals(1, animatic.currentIndex.sceneIndex, "the numpad arrow and Enter must pick the next slide")
    }

    /** The menu bar's Overview item toggles the grid through a hoisted [OverviewVisibility]. */
    @Test
    fun hoistedVisibilityOpensAndClosesTheOverview() = runComposeUiTest {
        lateinit var animatic: Animatic
        lateinit var visibility: OverviewVisibility
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            visibility = rememberOverviewVisibility()
            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
        }
        waitForIdle()
        fun overviewOpen() = onAllNodesWithText("Scene 2").fetchSemanticsNodes().isNotEmpty()

        runOnIdle { visibility.toggle() }
        waitUntil(conditionDescription = "toggle opens the overview", timeoutMillis = 5_000) { overviewOpen() }
        mainClock.advanceTimeBy(1_000)
        runOnIdle { visibility.toggle() }
        waitUntil(conditionDescription = "toggle closes the overview", timeoutMillis = 5_000) { !overviewOpen() }
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)
    }

    /** Two beats with a 5 s animation between them, and a second slide. */
    private val slowDeck = Storyboard.build(title = "OverviewDuringAdvance") {
        scene(frames = listOf(0, 1)) {
            val x by transition.animateFloat(
                transitionSpec = { tween(durationMillis = 5_000, easing = LinearEasing) },
                label = "x",
            ) { frame -> if (frame is Frame.Value) frame.value.toFloat() else 0f }
            Text("x=$x")
        }
        scene(frames = listOf(0)) { Text("Next") }
    }

    /** Where [slowDeck] rests after [move] ran for 1 s and the overview then opened and closed. */
    private fun landingAfterOpeningDuring(
        from: Storyboard.Index = Storyboard.Index(0, 0),
        to: Storyboard.Index = Storyboard.Index(0, 1),
        move: suspend (Animatic) -> Unit,
    ): Storyboard.Index {
        var landed: Storyboard.Index? = null
        runComposeUiTest {
            mainClock.autoAdvance = false
            lateinit var animatic: Animatic
            lateinit var scope: CoroutineScope
            val visibility = OverviewVisibility()
            setContent {
                scope = rememberCoroutineScope()
                animatic = rememberAnimatic(storyboard = { slowDeck })
                EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
            }
            mainClock.advanceTimeBy(200)
            runOnIdle { scope.launch { move(animatic) } }
            mainClock.advanceTimeBy(1_000)
            runOnIdle {
                assertEquals(from, animatic.currentIndex, "the story is still between the beats")
                assertEquals(to, animatic.targetIndex)
                visibility.open()
            }
            mainClock.advanceTimeBy(1_000)
            runOnIdle { visibility.close() }
            mainClock.advanceTimeBy(1_000)
            landed = runOnIdle { animatic.currentIndex }
        }
        return landed!!
    }

    /** Opening the overview ends a running advance; closing it again must not take the press back. */
    @Test
    fun openingTheOverviewDuringAnAdvanceKeepsTheStep() {
        assertEquals(Storyboard.Index(0, 1), landingAfterOpeningDuring { it.advance(AdvanceDirection.Forward) })
    }

    /** A story that a scrub left between two beats has no press to keep. */
    @Test
    fun openingTheOverviewOnAPausedScrubStaysOnItsBeat() {
        assertEquals(Storyboard.Index(0, 0), landingAfterOpeningDuring { it.seekToSegment(0, 0.4f) })
    }

    /** A scrub can also rest between two slides, where the next slide is the target too. */
    @Test
    fun openingTheOverviewOnAScrubBetweenSlidesStaysOnItsBeat() {
        val beforeCut = Storyboard.Index(0, 1)
        val landed = landingAfterOpeningDuring(from = beforeCut, to = Storyboard.Index(1, 0)) { animatic ->
            animatic.seekToSegment(animatic.stateDescriptors.first { it.isBoundaryStart }.stateIndex, 0f)
        }
        assertEquals(beforeCut, landed)
    }
}
