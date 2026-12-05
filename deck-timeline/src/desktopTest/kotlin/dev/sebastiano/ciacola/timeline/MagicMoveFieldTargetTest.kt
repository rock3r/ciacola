package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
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
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A value typed in a Magic Move field goes to the element it was typed for. Moving the selection to
 * another element, or closing the pane, before committing must never write it to the next element,
 * even when both elements show the same value.
 */
@OptIn(ExperimentalTestApi::class)
class MagicMoveFieldTargetTest {

    private fun box(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private val deck = DeckDocument(
        id = "mm-fields",
        title = "Magic Move fields",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "a",
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear),
                nodes = listOf(box("one", 0.0, 100.0), box("two", 0.0, 200.0)),
            ),
            SlideSpec(id = "b", nodes = listOf(box("one", 400.0, 100.0), box("two", 400.0, 200.0))),
        ),
    )

    private fun DocumentTimelineController.moveTrackId(id: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == id && it.trackPlan.kind == TrackKind.TransitionMove }
        .trackId

    private val DocumentTimelineController.transition get() = store.document.slides[0].transition!!

    private fun ComposeUiTest.show(): DocumentTimelineController {
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 0)
        controller.selectTrack(controller.moveTrackId("one"))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.type(field: String, text: String) {
        val node = onNodeWithTag("ciacola-commit-field-$field", useUnmergedTree = true)
        node.performClick()
        waitForIdle()
        node.performTextReplacement(text)
        waitForIdle()
    }

    private fun ComposeUiTest.shown(field: String): String =
        onNodeWithTag("ciacola-commit-field-$field", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `a duration typed for one element stays with it when another is selected`() = runComposeUiTest {
        val controller = show()
        // Both elements show the same 600 ms, so only the target tells them apart.
        assertEquals("600", shown("mm-element-duration"))
        type("mm-element-duration", "1500")

        runOnIdle { controller.selectTrack(controller.moveTrackId("two")) }
        waitForIdle()
        assertEquals(1500, controller.transition.elements["one"]?.durationMs, "one got the typed value")
        assertNull(controller.transition.elements["two"], "two is unchanged")
        assertEquals("600", shown("mm-element-duration"), "the field now shows two's own value")

        // An edit for two, committed with Enter, goes to two and leaves one alone.
        type("mm-element-duration", "1200")
        onNodeWithTag("ciacola-commit-field-mm-element-duration", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1200, controller.transition.elements["two"]?.durationMs)
        assertEquals(1500, controller.transition.elements["one"]?.durationMs)
    }

    @Test
    fun `a delay typed for one element stays with it when another is selected`() = runComposeUiTest {
        val controller = show()
        type("mm-element-delay", "250")
        runOnIdle { controller.selectTrack(controller.moveTrackId("two")) }
        waitForIdle()
        assertEquals(mapOf("one" to 250), controller.transition.stagger?.manual, "only one got the delay")
        assertEquals("0", shown("mm-element-delay"))
    }

    @Test
    fun `an edit typed before the pane closes is kept for its element`() = runComposeUiTest {
        val controller = show()
        type("mm-element-duration", "900")
        runOnIdle { controller.clearSelection() }
        waitForIdle()
        assertEquals(900, controller.transition.elements["one"]?.durationMs)
        assertNull(controller.transition.elements["two"])
    }

    @Test
    fun `selecting another element without typing writes nothing`() = runComposeUiTest {
        val controller = show()
        onNodeWithTag("ciacola-commit-field-mm-element-duration", useUnmergedTree = true).performClick()
        waitForIdle()
        runOnIdle { controller.selectTrack(controller.moveTrackId("two")) }
        waitForIdle()
        assertEquals(emptyMap(), controller.transition.elements)
        assertEquals(false, controller.store.canUndo, "no empty undo step")
    }
}
