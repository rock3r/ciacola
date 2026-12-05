package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** `⌘↓` / `⌘↑` in Edit step from the slide on stage, also after a scrub paused between slides. */
@OptIn(ExperimentalTestApi::class)
class StudioSlideStepTest {
    private fun ComposeUiTest.settle(job: () -> Job) {
        lateinit var running: Job
        runOnIdle { running = job() }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            running.isCompleted
        }
        waitForIdle()
    }

    private fun ComposeUiTest.stepAndSettle(animatic: Animatic, scope: CoroutineScope, delta: Int) {
        runOnIdle { animatic.stepSlides(delta, scope) }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            animatic.activeFraction <= 0f && animatic.currentIndex == animatic.targetIndex
        }
        waitForIdle()
    }

    @Test
    fun aScrubPausedAtTheStartOfACrossSlideSegmentStepsFromTheSlideOnStage() = runComposeUiTest {
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        val deck = buildFoundationTestStoryboard()
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            Box(Modifier.size(960.dp, 540.dp)) { Easel(animatic) }
        }
        waitForIdle()
        // The segment that leaves slide 2 (scene 1) for slide 3 (scene 2).
        val leaveScene1 = animatic.stateDescriptors.first { it.sceneIndex == 1 && it.isBoundaryEnd }.stateIndex
        fun pauseOnLeaveScene1() {
            settle { scope.launch { animatic.seekToSegment(leaveScene1, 0f) } }
            settle { scope.launch { animatic.seekToSegment(leaveScene1, 0f) } }
            assertEquals(1, animatic.presentedLocation().first, "the stage shows slide 2")
            assertEquals(2, animatic.targetIndex.sceneIndex, "the paused scrub already targets slide 3")
        }

        pauseOnLeaveScene1()
        stepAndSettle(animatic, scope, +1)
        assertEquals(2, animatic.presentedLocation().first, "Next goes to slide 3, not past it")

        pauseOnLeaveScene1()
        stepAndSettle(animatic, scope, -1)
        assertEquals(0, animatic.presentedLocation().first, "Previous goes to slide 1, not back to slide 2")
    }
}
