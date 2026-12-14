package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** A fixed-height text frame whose text is taller than the frame shows an overflow marker in Edit (#284). */
@OptIn(ExperimentalTestApi::class)
class TextFrameOverflowTest {

    /** 50 units per line, as if every line laid out at 50 whatever the width. */
    private val perLine = DocumentTextHeightMeasurer { payload, _ -> 50.0 * (payload.value.plainText.count { it == '\n' } + 1) }

    private fun text(lines: Int, layout: String? = null, autofit: Boolean? = null) = TextPayload(
        value = RichTextValue.Plain(List(lines) { "Line ${it + 1}" }.joinToString("\n")),
        layout = layout,
        autofit = autofit,
    )

    private val frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0)

    @Test
    fun `text taller than a fixed-height frame overflows by the difference`() {
        assertEquals(50.0, textFrameOverflow(text(3), frame, perLine))
    }

    @Test
    fun `text that fits, or is within rounding of the frame, does not overflow`() {
        assertEquals(0.0, textFrameOverflow(text(2), frame, perLine))
        assertEquals(0.0, textFrameOverflow(text(2), frame.copy(h = 99.5), perLine))
    }

    @Test
    fun `frames whose height follows or shrinks the text never overflow`() {
        assertEquals(0.0, textFrameOverflow(text(5, layout = TextLayouts.BOX), frame, perLine), "a text box hugs its text")
        assertEquals(0.0, textFrameOverflow(text(5, autofit = true), frame, perLine), "shrink to fit makes the text smaller")
        assertEquals(0.0, textFrameOverflow(text(5), frame.copy(h = null), perLine), "no fixed height")
        assertEquals(0.0, textFrameOverflow(text(5), frame.copy(w = null), perLine), "a flow child sized by its layout")
    }

    private fun doc(vararg nodes: NodeSpec) = DeckDocument(
        id = "overflow",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s1", nodes = nodes.toList())),
    )

    private val overflowing = NodeSpec(id = "tall", frame = frame, text = text(3))
    private val fitting = NodeSpec(id = "fits", frame = frame.copy(y = 400.0), text = text(1))
    private val box = NodeSpec(id = "box", frame = frame.copy(y = 700.0, h = null), text = text(4, layout = TextLayouts.BOX))

    private fun controllerSelecting(vararg ids: String): DocumentElementInspectorController {
        val store = DeckDocumentStore(doc(overflowing, fitting, box), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            textHeightMeasurer = perLine
            selectLocation("s1", 0)
            ids.forEach { selectNode(it, additive = true) }
        }
    }

    @Test
    fun `the selected overflowing frame shows the marker in Edit, and fitting frames and text boxes do not`() = runComposeUiTest {
        val c = controllerSelecting("tall", "fits", "box")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = 0.5f) }
            }
        }
        onNodeWithTag(textOverflowMarkerTag("tall")).assertExists()
        onNodeWithTag(textOverflowMarkerTag("fits")).assertDoesNotExist()
        onNodeWithTag(textOverflowMarkerTag("box")).assertDoesNotExist()
    }

    @Test
    fun `an overflowing frame that is not selected shows no marker`() = runComposeUiTest {
        val c = controllerSelecting("fits")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = 0.5f) }
            }
        }
        onNodeWithTag(textOverflowMarkerTag("tall")).assertDoesNotExist()
    }

    @Test
    fun `the marker is absent outside Edit, where the stage overlay is disabled`() = runComposeUiTest {
        val c = controllerSelecting("tall")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = 0.5f, enabled = false) }
            }
        }
        onNodeWithTag(textOverflowMarkerTag("tall")).assertDoesNotExist()
    }

    @Test
    fun `the marker sits centred under the end of the text`() = runComposeUiTest {
        val c = controllerSelecting("tall")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
            }
        }
        val bounds = onNodeWithTag(textOverflowMarkerTag("tall")).fetchSemanticsNode().boundsInRoot
        val d = density.density
        // The frame spans x 100..500 and ends at y 200, and its text runs 50 further: at half size, the
        // text ends at y 125 and the marker is centred at x 150, 6 dp below it.
        assertEquals(150f * d, (bounds.left + bounds.right) / 2f, 1f * d)
        assertEquals(131f * d, bounds.top, 1f * d)
    }
}
