package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.text.Text
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** `rememberAnimatic(restoreIndex = ...)` finds the scene on stage again after scenes moved. */
@OptIn(ExperimentalTestApi::class)
class AnimaticRestoreIndexTest {

    private var names by mutableStateOf(listOf("a", "b", "c"))
    private val composed = mutableListOf<String>()
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope

    /** Every scene has two beats, and moves something on each of them and between scenes. */
    private fun deck(names: List<String>) = Storyboard.build(title = names.joinToString()) {
        for (name in names) {
            scene(
                frames = listOf(0, 1),
                enterTransition = { fadeIn(tween(400)) },
                exitTransition = { fadeOut(tween(400)) },
            ) {
                composed += name
                val x by transition.animateFloat(transitionSpec = { tween(400) }, label = "x") { frame ->
                    when (frame) {
                        is Frame.Value -> frame.value + 1f
                        Frame.Start -> 0f
                        Frame.End -> 3f
                    }
                }
                Text("$name x=$x")
            }
        }
    }

    private fun ComposeUiTest.show(restoreByName: Boolean = true) {
        mainClock.autoAdvance = false
        setContent {
            scope = rememberCoroutineScope()
            val current = names
            val played = remember { arrayOf(current) }
            val board = remember(current) { deck(current) }
            val restore: (Storyboard.Index) -> Storyboard.Index = { index ->
                Storyboard.Index(current.indexOf(played[0][index.sceneIndex]).coerceAtLeast(0), index.frameIndex)
            }
            animatic = rememberAnimatic(restoreIndex = restore.takeIf { restoreByName }, storyboard = { board })
            SideEffect { played[0] = current }
            Box(Modifier.size(200.dp, 120.dp)) { Easel(animatic) }
        }
        mainClock.advanceTimeBy(200)
    }

    private fun ComposeUiTest.pause(fromStateIndex: Int) {
        runOnIdle { scope.launch { animatic.seekToSegment(fromStateIndex, 0.5f) } }
        mainClock.advanceTimeBy(1_000)
        runOnIdle { assertTrue(animatic.isRestingMidSegment, "the scrub is paused inside a segment") }
    }

    private fun ComposeUiTest.change(to: List<String>) {
        composed.clear()
        runOnIdle { names = to }
        mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun theSceneOnStageIsFoundAgainAndNoOtherSceneIsComposed() = runComposeUiTest {
        show()
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 1)) } }
        mainClock.advanceTimeBy(500)

        change(listOf("new", "a", "b", "c"))

        assertEquals(Storyboard.Index(2, 1), animatic.currentIndex)
        assertEquals(setOf("b"), composed.toSet())
    }

    @Test
    fun withoutARestoreIndexThePositionStaysTheSameByNumber() = runComposeUiTest {
        show(restoreByName = false)
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 1)) } }
        mainClock.advanceTimeBy(500)

        change(listOf("new", "a", "b", "c"))

        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex)
    }

    @Test
    fun aScrubPausedInsideABuildStepMovesWithItsScene() = runComposeUiTest {
        show()
        // a0 a1 End | Start b0 b1: the step from b0 to b1 starts at state 4.
        pause(fromStateIndex = 4)

        change(listOf("new", "a", "b", "c"))

        val from = animatic.stateDescriptors[animatic.activeFromStateIndex]
        assertEquals(2 to 0, from.sceneIndex to from.frameIndex)
        assertTrue(abs(animatic.activeFraction - 0.5f) < 0.05f, "fraction ${animatic.activeFraction}")
        assertEquals(setOf("b"), composed.toSet())
    }

    @Test
    fun aScrubPausedBetweenTwoScenesStaysWhileTheyFollowEachOther() = runComposeUiTest {
        show()
        // State 2 is a's End, state 3 is b's Start.
        pause(fromStateIndex = 2)

        change(listOf("new", "a", "b", "c"))

        val from = animatic.stateDescriptors[animatic.activeFromStateIndex]
        assertEquals(1, from.sceneIndex)
        assertTrue(from.isBoundaryEnd, "still between the two scenes")
        assertTrue(abs(animatic.activeFraction - 0.5f) < 0.05f, "fraction ${animatic.activeFraction}")
        assertTrue(composed.none { it == "new" || it == "c" }, "composed $composed")
    }

    @Test
    fun aScrubPausedBetweenTwoScenesRestsOnTheSecondWhenASceneComesBetweenThem() = runComposeUiTest {
        show()
        pause(fromStateIndex = 2)

        change(listOf("a", "new", "b", "c"))

        assertEquals(Storyboard.Index(2, 0), animatic.currentIndex)
        assertEquals(animatic.activeFromStateIndex, animatic.activeToStateIndex, "at rest")
        assertEquals(setOf("b"), composed.toSet())
    }
}
