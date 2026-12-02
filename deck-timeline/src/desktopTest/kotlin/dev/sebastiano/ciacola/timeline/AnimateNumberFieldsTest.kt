package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Animate's numeric fields are the shared InspectorNumberField: scrub on the body, arrows on Bezier (#150). */
@OptIn(ExperimentalTestApi::class)
class AnimateNumberFieldsTest {

    private fun DocumentTimelineController.prose() = store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single()

    private fun ComposeUiTest.showProse(): DocumentTimelineController {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    @Test
    fun `dragging the Delay field body scrubs it in one undo step`() = runComposeUiTest {
        val controller = showProse()
        val before = controller.prose().delayMs ?: 0
        onNodeWithTag("ciacola-scrub-input-track-delay", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(60f, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        val after = controller.prose().delayMs ?: 0
        assertTrue(after > before, "the drag raised the delay, was $before then $after")
        runOnIdle { controller.store.undo() }
        assertEquals(before, controller.prose().delayMs ?: 0, "one undo step for the whole drag")
    }

    @Test
    fun `Up in a Bezier field steps it by 0_01`() = runComposeUiTest {
        val controller = showProse()
        val x1 = onNodeWithTag("ciacola-scrub-input-bezier-x1", useUnmergedTree = true)
        x1.performClick()
        waitForIdle()
        // The editor shows the build's effective curve; start from what the field shows.
        val start = x1.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.toDouble()
        x1.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        val curve = assertIs<Curve.Bezier>(controller.prose().curve)
        assertEquals(start + 0.01, curve.x1, 1e-9)
    }
}
