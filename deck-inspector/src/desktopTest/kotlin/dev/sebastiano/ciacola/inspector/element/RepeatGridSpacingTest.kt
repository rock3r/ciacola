package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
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
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A grid of copies with no `spacing` is spaced by the size the node draws. Setting one side of the
 * spacing must keep the other side where the stage draws it, also when the frame stores no such side.
 */
@OptIn(ExperimentalTestApi::class)
class RepeatGridSpacingTest {

    /** A text box as Studio makes it: a width, and a height that follows the text. */
    private fun textBox(x: Double, y: Double) = NodeSpec(
        id = "a",
        frame = FrameSpec(x = x, y = y, w = 200.0),
        text = TextPayload(value = RichTextValue.Plain("copy me")),
        repeat = RepeatSpec(layout = RepeatLayouts.GRID),
    )

    /** Types [text] into the field [tag] of node `a` on a slide with [root], measured as [measured], and returns the spacing. */
    private fun ComposeUiTest.spacingAfterTyping(root: NodeSpec, measured: Map<String, Rect>, tag: String, text: String): Vec2 {
        val slide = SlideSpec(id = "s1", nodes = listOf(root), beats = listOf(BeatSpec()))
        val store = DeckDocumentStore(DeckDocument(id = "grid", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("a")
        controller.stageBoundsProvider = { id -> measured[id] }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        return assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, "a")?.repeat?.spacing)
    }

    @Test
    fun `setting the grid spacing X of a text box keeps its rows where they are`() = runComposeUiTest {
        val spacing = spacingAfterTyping(
            root = textBox(100.0, 100.0),
            measured = mapOf("a" to Rect(100f, 100f, 300f, 140f)),
            tag = "ciacola-repeat-spacingX",
            text = "300",
        )
        assertEquals(300.0, spacing.x, 1e-3)
        assertEquals(44.0, spacing.y, 1e-3, "The rows stay 1.1 times the drawn height apart")
    }

    @Test
    fun `a height stored on a text box does not change its grid spacing`() = runComposeUiTest {
        val box = textBox(100.0, 100.0)
        val spacing = spacingAfterTyping(
            root = box.copy(frame = box.frame?.copy(h = 300.0), text = box.text?.copy(layout = TextLayouts.BOX)),
            measured = mapOf("a" to Rect(100f, 100f, 300f, 140f)),
            tag = "ciacola-repeat-spacingX",
            text = "300",
        )
        assertEquals(44.0, spacing.y, 1e-3)
    }

    @Test
    fun `the grid spacing of a text box in a scaled container is in the size before the scale`() = runComposeUiTest {
        val container = NodeSpec(
            id = "p",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 400.0),
            scale = ScaleValue.Uniform(2.0),
            stack = ContainerPayload(children = listOf(textBox(20.0, 20.0))),
        )
        val spacing = spacingAfterTyping(
            root = container,
            // 200 x 40 before the container draws it twice as large.
            measured = mapOf("a" to Rect(0f, 0f, 400f, 80f)),
            tag = "ciacola-repeat-spacingX",
            text = "300",
        )
        assertEquals(44.0, spacing.y, 1e-3)
    }
}
