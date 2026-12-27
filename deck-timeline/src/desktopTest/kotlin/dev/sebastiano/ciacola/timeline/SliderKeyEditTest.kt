package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Animate sliders moved with the keyboard. An edit ends when the focus leaves the slider with
 * the key still down, and an arrow always moves the loop pause.
 */
@OptIn(ExperimentalTestApi::class)
class SliderKeyEditTest {

    private fun text(id: String, y: Double, build: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("Text $id"), style = "body"),
        builds = listOf(build),
    )

    private fun controller(): DocumentTimelineController = TimelineFixtures.controller(
        DeckDocument(
            id = "slider-keys",
            title = "Slider keys",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        text("spring", 100.0, Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300, curve = Curve.Spring(damping = 0.6, stiffness = 300.0))),
                        text("axis", 250.0, Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }, durationMs = 300)),
                        NodeSpec(id = "pulse", frame = FrameSpec(x = 1100.0, y = 200.0, w = 400.0, h = 300.0), specimen = SpecimenPayload(ref = "demo.pulse")),
                    ),
                ),
            ),
        ),
    ).apply { fontAxisCatalog = FontAxisCatalog { _, _ -> listOf(VariationAxisRange("wght", 100f, 400f, 900f)) } }

    private fun DocumentTimelineController.selectBuildOf(nodeId: String) = selectTrack(
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().first { it.nodeId == nodeId }.trackId,
    )

    private fun DocumentTimelineController.loop(): DocumentTimelineTrackRef.LoopTrackBar =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()

    private fun ComposeUiTest.showInspector(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.focusSlider(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).requestFocus()
        waitForIdle()
        onNodeWithTag(tag, useUnmergedTree = true).assertIsFocused()
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** Holds Right on [tag], leaves with Tab, releases Right, and checks the store at each point. */
    private fun ComposeUiTest.leaveWithTheArrowDown(controller: DocumentTimelineController, tag: String) {
        showInspector(controller)
        val store = controller.store
        val initial = store.document
        val steps = store.undoHistoryLabels().size
        focusSlider(tag)
        onRoot().performKeyInput { keyDown(Key.DirectionRight) }
        waitForIdle()
        assertTrue(store.hasOpenTransaction, "the edit is open while the key is down")
        val moved = store.document
        assertNotEquals(initial, moved, "the key moves the slider")

        press(Key.Tab)
        onNodeWithTag(tag, useUnmergedTree = true).assertIsNotFocused()
        assertFalse(store.hasOpenTransaction, "leaving the slider ends its edit")
        onRoot().performKeyInput { keyUp(Key.DirectionRight) }
        waitForIdle()

        assertFalse(store.hasOpenTransaction, "the late release opens nothing")
        assertEquals(moved, store.document, "the edit is saved, and the late release changes nothing")
        assertEquals(steps + 1, store.undoHistoryLabels().size, "one undo step: ${store.undoHistoryLabels()}")
        assertTrue(store.edit("Rename") { it.copy(title = "Next edit") }, "the store accepts the next edit")
    }

    @Test
    fun `a click on the stiffness slider keeps a damping that was typed and not saved yet`() = runComposeUiTest {
        val controller = controller().apply { selectBuildOf("spring") }
        showInspector(controller)
        fun spring() = controller.store.document.slides.single().nodes.first { it.id == "spring" }.builds.single().curve as Curve.Spring
        val field = onNodeWithTag("ciacola-scrub-input-spring-damping", useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performTextReplacement("0.9")
        waitForIdle()
        assertEquals(0.6, spring().damping, "nothing is saved while typing")

        onNodeWithTag("ciacola-inspector-stiffness-slider", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
        }
        waitForIdle()
        onNodeWithTag("ciacola-inspector-stiffness-slider", useUnmergedTree = true).performMouseInput { release() }
        waitForIdle()

        assertEquals(0.9, spring().damping, "the typed damping is saved")
        assertNotEquals(300.0, spring().stiffness, "the click moves the stiffness")
    }

    @Test
    fun `leaving the damping slider with the arrow down ends its edit`() = runComposeUiTest {
        leaveWithTheArrowDown(controller().apply { selectBuildOf("spring") }, "ciacola-inspector-damping-slider")
    }

    @Test
    fun `leaving the stiffness slider with the arrow down ends its edit`() = runComposeUiTest {
        leaveWithTheArrowDown(controller().apply { selectBuildOf("spring") }, "ciacola-inspector-stiffness-slider")
    }

    @Test
    fun `leaving an axis slider with the arrow down ends its edit`() = runComposeUiTest {
        leaveWithTheArrowDown(controller().apply { selectBuildOf("axis") }, "ciacola-track-axis-wght-slider")
    }

    @Test
    fun `leaving the loop period slider with the arrow down ends its edit`() = runComposeUiTest {
        val controller = controller()
        val loopId = controller.loop().loopId
        controller.selectLoop(loopId)
        leaveWithTheArrowDown(controller, "ciacola-loop-period-slider-$loopId")
    }

    /** The fixture's loop takes 4 seconds, so an arrow moved its pause before the step fix too. */
    @Test
    fun `leaving the loop pause slider with the arrow down ends its edit`() = runComposeUiTest {
        val controller = controller()
        val loopId = controller.loop().loopId
        controller.selectLoop(loopId)
        leaveWithTheArrowDown(controller, "ciacola-loop-pause-slider-$loopId")
    }

    private fun shortLoop(pauseMs: Long): Pair<DocumentTimelineController, String> {
        val controller = controller()
        val loopId = controller.loop().loopId
        controller.selectLoop(loopId)
        assertTrue(controller.setLoopPeriodMs(loopId, 1_400L))
        if (pauseMs > 0L) assertTrue(controller.setLoopPauseMs(loopId, pauseMs))
        return controller to "ciacola-loop-pause-slider-$loopId"
    }

    @Test
    fun `an arrow moves the pause of a short loop by one step each way`() = runComposeUiTest {
        val (controller, tag) = shortLoop(pauseMs = 0L)
        showInspector(controller)
        val steps = controller.store.undoHistoryLabels().size
        focusSlider(tag)
        val pauses = listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionLeft, Key.DirectionLeft, Key.DirectionLeft).map { key ->
            press(key)
            controller.loop().effectivePauseMs
        }
        assertEquals(listOf(50L, 100L, 50L, 0L, 0L), pauses)
        assertFalse(controller.store.hasOpenTransaction)
        assertEquals(steps + 4, controller.store.undoHistoryLabels().size, "each press that moves the pause is one undo step")
    }

    @Test
    fun `an arrow never moves a pause between two steps the wrong way`() = runComposeUiTest {
        val (controller, tag) = shortLoop(pauseMs = 240L)
        showInspector(controller)
        focusSlider(tag)
        press(Key.DirectionLeft)
        assertEquals(200L, controller.loop().effectivePauseMs)
    }

    /** A guard: this also passed before the fix. */
    @Test
    fun `a small drag of the pause goes to the nearest step and no further`() = runComposeUiTest {
        val (controller, tag) = shortLoop(pauseMs = 0L)
        showInspector(controller)
        val slider = onNodeWithTag(tag, useUnmergedTree = true)
        val seen = mutableListOf<Long>()
        slider.performTouchInput { down(Offset(width * 0.3f, height / 2f)) }
        repeat(40) {
            slider.performTouchInput { moveBy(Offset(1f, 0f), delayMillis = 16L) }
            waitForIdle()
            // The first moves only start the drag.
            controller.loop().effectivePauseMs.let { if (it > 0L) seen += it }
        }
        slider.performTouchInput { up() }
        waitForIdle()
        assertTrue(seen.last() > seen.first(), "the drag moves the pause: $seen")
        assertTrue(seen.zipWithNext().any { (a, b) -> a == b }, "a move smaller than half a step stays on it: $seen")
        assertTrue(seen.zipWithNext().all { (a, b) -> b - a in 0L..50L }, "the drag visits every step: $seen")
        assertFalse(controller.store.hasOpenTransaction)
    }
}
