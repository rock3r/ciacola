package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A value typed in a motion field is saved on the step, transition or animations it was typed for,
 * even when the selection moves to others that show the same value before it is committed.
 */
@OptIn(ExperimentalTestApi::class)
class MotionFieldTargetTest {

    private fun box(id: String, beat: Int) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)),
    )

    private val dissolve = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500, curve = Curve.Linear)

    private val deck = DeckDocument(
        id = "motion-fields",
        title = "Motion fields",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "a",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(box("one", 1), box("two", 1), box("three", 1), box("four", 1), box("five", 2), box("six", 2)),
                transition = dissolve,
            ),
            SlideSpec(id = "b", transition = dissolve),
            SlideSpec(id = "c"),
        ),
    )

    private fun ComposeUiTest.show(select: (DocumentTimelineController) -> Unit): DocumentTimelineController {
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        select(controller)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.type(field: String, text: String) {
        val node = onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true)
        node.performClick()
        waitForIdle()
        node.performTextReplacement(text)
        waitForIdle()
    }

    private fun ComposeUiTest.shown(field: String): String =
        onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `a transition duration stays with its transition when the next one is selected`() = runComposeUiTest {
        val controller = show { it.selectTransitionHeader("a", "b") }
        type("transition-duration", "900")
        runOnIdle { controller.selectTransitionHeader("b", "c") }
        waitForIdle()
        assertEquals(listOf(900, 500), controller.store.document.slides.mapNotNull { it.transition?.durationMs })
        assertEquals("500", shown("transition-duration"), "the next transition shows its own duration")
    }

    @Test
    fun `a step up on a transition longer than five seconds does not cut it`() = runComposeUiTest {
        val controller = show { it.selectTransitionHeader("a", "b") }
        runOnIdle { controller.updateTransitionDuration("a", 8_000) }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-transition-duration", useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(8_050, controller.store.document.slides[0].transition?.durationMs)
    }

    @Test
    fun `a step's stagger stays with its step when another step is selected`() = runComposeUiTest {
        val controller = show { it.selectBeatHeader("a", 1) }
        type("beat-stagger", "40")
        runOnIdle { controller.selectBeatHeader("a", 2) }
        waitForIdle()
        assertEquals(listOf(null, 40, null), controller.store.document.slides[0].beats.map { it.stagger?.ms })
        assertEquals("0", shown("beat-stagger"))
    }

    @Test
    fun `a shared duration stays with the elements it was typed for`() = runComposeUiTest {
        val controller = show { it.stageSelectionIds = listOf("one", "two") }
        type("multi-duration", "700")
        runOnIdle { controller.stageSelectionIds = listOf("three", "four") }
        waitForIdle()
        val durations = controller.store.document.slides[0].nodes.take(4).map { (it.builds.single() as Build.Enter).durationMs }
        assertEquals(listOf<Int?>(700, 700, 300, 300), durations)
        assertEquals("300", shown("multi-duration"))
    }

    @Test
    fun `spring values stay with the curve they were typed for`() = runComposeUiTest {
        val spring = Curve.Spring(damping = 0.72, stiffness = 380.0)
        var target by mutableStateOf("one")
        val saved = mutableListOf<Pair<String, Curve>>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 700.dp)) {
                    val shownTarget = target
                    DocumentTimelineCurveEditor(
                        targetKey = shownTarget,
                        curve = spring,
                        onBeginGesture = {},
                        onCommitGesture = {},
                        onCancelGesture = {},
                        onCurveChanged = { curve, _ -> saved += shownTarget to curve },
                    )
                }
            }
        }
        waitForIdle()
        type("spring-damping", "0.5")
        runOnIdle { target = "two" }
        waitForIdle()
        type("spring-stiffness", "500")
        runOnIdle { target = "three" }
        waitForIdle()
        assertEquals(listOf<Pair<String, Curve>>("one" to spring.copy(damping = 0.5), "two" to spring.copy(stiffness = 500.0)), saved)
        assertEquals("0.72", shown("spring-damping"))
        assertEquals("380", shown("spring-stiffness"))
    }
}
