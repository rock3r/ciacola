package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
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
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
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

    private val aligns = listOf(null, TextVerticalAligns.TOP, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM)

    /** [perLine] with the surface padding on top, as the stage's own measurer counts it. */
    private val perLinePadded = DocumentTextHeightMeasurer { payload, width ->
        val padding = payload.surface?.padding
        perLine.heightAt(payload, width) + (padding?.top ?: 0.0) + (padding?.bottom ?: 0.0)
    }

    private fun spillOf(text: TextPayload): Double = textFrameSpill(text, frame.h!!, textFrameOverflow(text, frame, perLinePadded))

    @Test
    fun `text taller than its frame spills all of the difference below it at every alignment`() {
        for (align in aligns) {
            assertEquals(50.0, spillOf(text(3).copy(verticalAlign = align)), "align $align")
            assertEquals(0.0, spillOf(text(2).copy(verticalAlign = align)), "align $align: text that fits does not spill")
        }
    }

    @Test
    fun `text runs over the bottom padding before it spills out of the frame`() {
        val surface = SurfaceSpec(padding = PaddingSpec(top = 10.0, bottom = 30.0))
        for (align in aligns) {
            // Three lines start 10 below the frame top and end at 160: 60 past the bottom edge.
            assertEquals(60.0, spillOf(text(3).copy(surface = surface, verticalAlign = align)), "align $align")
            // Two lines end at 110: 10 past it, though the text is 40 too tall for its padded frame.
            assertEquals(10.0, spillOf(text(2).copy(surface = surface, verticalAlign = align)), "align $align")
        }
        // One line ends at 95: over the bottom padding, inside the frame.
        val inside = text(1).copy(surface = SurfaceSpec(padding = PaddingSpec(top = 45.0, bottom = 30.0)))
        assertEquals(25.0, textFrameOverflow(inside, frame, perLinePadded))
        assertEquals(0.0, spillOf(inside))
    }

    /** The bounds in dp of the marker of [node], the only one on the slide, on a stage at half size. */
    private fun ComposeUiTest.markerOf(node: NodeSpec): Rect {
        val c = DocumentElementInspectorController(DeckDocumentStore(doc(node), initialLoad = DeckLoadState.Loaded)).apply {
            textHeightMeasurer = perLinePadded
            selectLocation("s1", 0)
            selectNode(node.id)
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
            }
        }
        val b = onNodeWithTag(textOverflowMarkerTag(node.id)).fetchSemanticsNode().boundsInRoot
        val d = density.density
        return Rect(b.left / d, b.top / d, b.right / d, b.bottom / d)
    }

    @Test
    fun `the marker of middle aligned text sits under the end of the text`() = runComposeUiTest {
        // As for top aligned text: the text ends at y 125 dp and the marker is 6 dp below it.
        assertEquals(131f, markerOf(overflowing.copy(text = text(3).copy(verticalAlign = TextVerticalAligns.MIDDLE))).top, 1f)
    }

    @Test
    fun `the marker of bottom aligned text sits under the end of the text`() = runComposeUiTest {
        assertEquals(131f, markerOf(overflowing.copy(text = text(3).copy(verticalAlign = TextVerticalAligns.BOTTOM))).top, 1f)
    }

    @Test
    fun `the marker of a padded text sits under the end of the text, not of its padding`() = runComposeUiTest {
        val surface = SurfaceSpec(padding = PaddingSpec(top = 10.0, bottom = 30.0))
        // The text ends 60 past the bottom edge, at y 260: 130 dp at half size.
        assertEquals(136f, markerOf(overflowing.copy(text = text(3).copy(surface = surface))).top, 1f)
    }

    @Test
    fun `the marker of a scaled frame follows the scaled text`() = runComposeUiTest {
        // Twice the size about its centre, the frame spans y 50 to 250 and its text ends 100 further, at 350.
        val scaled = overflowing.copy(scale = ScaleValue.Uniform(2.0), text = text(3).copy(verticalAlign = TextVerticalAligns.MIDDLE))
        val marker = markerOf(scaled)
        assertEquals(181f, marker.top, 1f)
        assertEquals(150f, marker.center.x, 1f)
    }
}
