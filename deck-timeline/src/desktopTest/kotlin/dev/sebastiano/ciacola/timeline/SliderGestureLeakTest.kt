package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A slider unmounted or retargeted mid-drag must close its edit transaction (#227). */
@OptIn(ExperimentalTestApi::class)
class SliderGestureLeakTest {

    @Test
    fun `removing the loop pane mid-drag closes the transaction`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val loopId = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId
        controller.selectLoop(loopId)
        var shown by mutableStateOf(true)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 260.dp)) {
                    if (shown) DocumentTimelineRightInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        // Press and move without releasing: the drag is still in progress.
        onNodeWithTag("ciacola-loop-period-slider-$loopId").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(40f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(40f, 0f))
        }
        waitForIdle()
        assertTrue(controller.store.hasOpenTransaction, "the drag opened a transaction")

        shown = false
        waitForIdle()
        assertFalse(controller.store.hasOpenTransaction, "unmounting mid-drag must close the transaction")
    }

    @Test
    fun `a gesture commits once when its target changes or it leaves composition`() = runComposeUiTest {
        var begins = 0
        var commits = 0
        var target by mutableStateOf("a")
        var shown by mutableStateOf(true)
        lateinit var gesture: SliderGesture
        setContent {
            if (shown) {
                gesture = rememberSliderGesture(target, onBegin = { begins++ }, onCommit = { commits++ })
            }
        }
        waitForIdle()

        runOnIdle { gesture.onChange(); gesture.onChange() }
        assertEquals(1 to 0, begins to commits, "one begin per drag")

        target = "b"
        waitForIdle()
        assertEquals(1 to 1, begins to commits, "retargeting mid-drag commits the open drag")

        runOnIdle { gesture.onChange(); gesture.finish(); gesture.finish() }
        assertEquals(2 to 2, begins to commits, "finish commits once")

        runOnIdle { gesture.onChange() }
        shown = false
        waitForIdle()
        assertEquals(3 to 3, begins to commits, "leaving composition mid-drag commits")
    }
}
