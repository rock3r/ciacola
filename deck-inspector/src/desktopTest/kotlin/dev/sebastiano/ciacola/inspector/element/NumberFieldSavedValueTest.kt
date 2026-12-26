package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.EditBurst
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The number fields of the Design tab show and keep the values that the deck stores. */
@OptIn(ExperimentalTestApi::class)
class NumberFieldSavedValueTest {

    private fun box(id: String, x: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = 100.0, w = 100.0, h = 100.0),
        rotation = 100.0,
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun text(size: Double, lineHeight: Double) = NodeSpec(
        id = "text",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
        text = TextPayload(RichTextValue.Plain("Hello"), size = size, lineHeight = lineHeight),
    )

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = List(2) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "saved", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", beat)
            selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
            editAllBuilds = beat > 0
        }
    }

    private fun DocumentElementInspectorController.nodes() = store.document.slides.single().nodes

    private fun DocumentElementInspectorController.lineHeight() = nodes().single().text?.lineHeight

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.field(tag: String) = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)

    private fun ComposeUiTest.focus(tag: String) {
        field(tag).performScrollTo()
        field(tag).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.press(tag: String, key: Key) {
        field(tag).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.shown(tag: String): Double? =
        field(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text?.toDoubleOrNull()

    @Test
    fun `an Alt arrow changes position, size and rotation by half a unit, and the field shows it`() = runComposeUiTest {
        val c = controller(box("a", x = 100.0))
        show(c)
        val fields = listOf<Pair<String, (NodeSpec) -> Double?>>(
            "ciacola-doc-frame-x" to { it.frame?.x },
            "ciacola-doc-frame-y" to { it.frame?.y },
            "ciacola-doc-frame-w" to { it.frame?.w },
            "ciacola-doc-frame-h" to { it.frame?.h },
            "ciacola-doc-rotation" to { it.rotation },
        )
        for ((tag, read) in fields) {
            focus(tag)
            field(tag).performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionUp) } }
            waitForIdle()
            assertEquals(100.5, read(c.nodes().single()), tag)
            assertEquals(100.5, shown(tag), tag)
        }
    }

    @Test
    fun `a typed position that rounds to the saved one shows the saved one`() = runComposeUiTest {
        val c = controller(box("a", x = 100.0))
        show(c)
        focus("ciacola-doc-frame-x")
        field("ciacola-doc-frame-x").performTextReplacement("100.2")
        press("ciacola-doc-frame-x", Key.Enter)
        assertEquals(100.0, c.nodes().single().frame?.x)
        assertEquals(100.0, shown("ciacola-doc-frame-x"))
    }

    @Test
    fun `steps of a mixed selection in one burst are one undo step, also on all builds`() {
        for (beat in 0..1) {
            val c = controller(box("a", x = 100.0), box("b", x = 400.0), beat = beat)
            val before = c.store.document
            val editor = GridPropertyEditor(c, LayoutXProperty, c.editTargets())
            val burst = Any()
            repeat(3) { EditBurst.join(burst) { editor.step(1.0) } }
            assertEquals(listOf<Double?>(103.0, 403.0), c.nodes().map { it.frame?.x }, "build $beat")
            assertEquals(1, c.store.undoHistoryLabels().size, "build $beat")
            c.store.undo()
            assertEquals(before, c.store.document)
        }
    }

    @Test
    fun `an arrow stops the line height at the shortest length`() = runComposeUiTest {
        val c = controller(text(size = 60.0, lineHeight = 6.5))
        show(c)
        focus(LINE_HEIGHT)
        repeat(2) {
            press(LINE_HEIGHT, Key.DirectionDown)
            assertEquals(6.0, c.lineHeight(), "a smaller number is a multiplier of the size")
            assertEquals(6.0, shown(LINE_HEIGHT))
        }
    }

    @Test
    fun `a line height typed under the shortest length is an error`() = runComposeUiTest {
        val c = controller(text(size = 60.0, lineHeight = 80.0))
        show(c)
        focus(LINE_HEIGHT)
        field(LINE_HEIGHT).performTextReplacement("5")
        press(LINE_HEIGHT, Key.Enter)
        assertEquals(80.0, c.lineHeight())
        assertNotNull(field(LINE_HEIGHT).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error))
    }

    @Test
    fun `a multiplier on small text steps by one unit and stays a multiplier`() = runComposeUiTest {
        // 1.25 times a size of 4 is a line height of 5 units.
        val c = controller(text(size = 4.0, lineHeight = 1.25))
        show(c)
        assertEquals(5.0, shown(LINE_HEIGHT))
        focus(LINE_HEIGHT)
        press(LINE_HEIGHT, Key.DirectionDown)
        assertEquals(1.25, c.lineHeight(), "it is under the shortest length already, so it goes no lower")
        assertEquals(5.0, shown(LINE_HEIGHT))
        press(LINE_HEIGHT, Key.DirectionUp)
        assertEquals(6.0, c.lineHeight())
        assertEquals(6.0, shown(LINE_HEIGHT))
    }

    @Test
    fun `an arrow in the line height of text with size 0 saves the shortest length`() = runComposeUiTest {
        val c = controller(text(size = 0.0, lineHeight = 1.25))
        show(c)
        focus(LINE_HEIGHT)
        press(LINE_HEIGHT, Key.DirectionDown)
        assertEquals(6.0, c.lineHeight())
    }

    private companion object {
        const val LINE_HEIGHT = "ciacola-doc-text-line-height"
    }
}
