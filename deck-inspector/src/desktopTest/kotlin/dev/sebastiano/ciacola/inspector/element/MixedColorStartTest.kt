package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** With elements of different colours, the colour popover starts from the primary element's colour. */
@OptIn(ExperimentalTestApi::class)
class MixedColorStartTest {

    private val frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)

    private fun text(id: String, color: String? = null, surface: String? = null) = NodeSpec(
        id = id,
        frame = frame,
        text = TextPayload(value = RichTextValue.Plain("words"), color = color, surface = surface?.let { SurfaceSpec(fill = Fill.Solid(it)) }),
    )

    private fun shape(id: String, fill: String, stroke: String) = NodeSpec(
        id = id,
        frame = frame,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(fill), stroke = StrokeSpec(color = stroke, width = 2.0)),
    )

    /** Shows the inspector for the first two [nodes], the first one primary, and opens the popover of [row]. */
    private fun ComposeUiTest.openPopover(row: String, vararg nodes: NodeSpec): DeckDocumentStore {
        val deck = DeckDocument(id = "mixed", slides = listOf(SlideSpec(id = "s1", nodes = nodes.toList())))
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(nodes.take(2).map { it.id }.toSet(), primaryId = nodes.first().id)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-$row-value-name", useUnmergedTree = true).assertTextEquals("Mixed")
        press(onNodeWithTag("ciacola-$row-token-dropdown", useUnmergedTree = true))
        return store
    }

    private fun ComposeUiTest.pickerState(row: String, part: String): String? =
        onNodeWithTag("ciacola-$row-$part", useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun `each mixed row starts from the colour of the primary element`() {
        val rows = mapOf(
            "doc-text-color" to listOf(text("a", color = BLUE), text("b", color = RED)),
            "doc-surface-fill" to listOf(text("a", surface = BLUE), text("b", surface = RED)),
            "doc-shape-fill" to listOf(shape("a", fill = BLUE, stroke = GREEN), shape("b", fill = RED, stroke = GREEN)),
            "doc-shape-stroke" to listOf(shape("a", fill = GREEN, stroke = BLUE), shape("b", fill = GREEN, stroke = RED)),
            "doc-image-tint" to listOf(
                NodeSpec(id = "a", frame = frame, image = ImagePayload(src = "a.svg", tint = BLUE)),
                NodeSpec(id = "b", frame = frame, image = ImagePayload(src = "b.svg", tint = RED)),
            ),
            "doc-connector-stroke" to listOf(
                NodeSpec(id = "a", connector = ConnectorPayload(from = "t1", to = "t2", stroke = StrokeSpec(color = BLUE, width = 2.0))),
                NodeSpec(id = "b", connector = ConnectorPayload(from = "t2", to = "t1", stroke = StrokeSpec(color = RED, width = 2.0))),
                text("t1"),
                text("t2"),
            ),
            "doc-mark-color" to listOf(
                NodeSpec(id = "a", mark = MarkPayload(anchor = "t1", style = "highlighter", color = BLUE)),
                NodeSpec(id = "b", mark = MarkPayload(anchor = "t1", style = "highlighter", color = RED)),
                text("t1"),
            ),
        )
        val started = mutableMapOf<String, String?>()
        for ((row, nodes) in rows) runComposeUiTest {
            openPopover(row, *nodes.toTypedArray())
            started[row] = pickerState(row, "hue-bar")
        }
        assertEquals<Map<String, String?>>(rows.mapValues { "240 degrees" }, started, "the hue of blue")
    }

    @Test
    fun `opening writes nothing, and a pick starts from the primary colour and reaches both`() = runComposeUiTest {
        val row = "doc-shape-fill"
        val store = openPopover(row, shape("a", fill = BLUE, stroke = GREEN), shape("b", fill = RED, stroke = GREEN))
        val before = store.document
        onNodeWithTag("ciacola-$row-input", useUnmergedTree = true).assertTextEquals("")
        // Half the saturation at full brightness: only the hue comes from where the picker started.
        onNodeWithTag("ciacola-$row-sv-canvas", useUnmergedTree = true).performMouseInput { click(Offset(width / 2f, 0f)) }
        waitForIdle()
        val fills = store.document.slides.single().nodes.map { (it.shape?.fill as Fill.Solid).color }
        assertEquals(1, fills.distinct().size, "both shapes: $fills")
        val (red, green, blue) = fills.first().removePrefix("#").chunked(2).map { it.toInt(16) }
        assertEquals(listOf(true, true, 255), listOf(red in 120..135, green in 120..135, blue), "a light blue: ${fills.first()}")
        runOnIdle { store.undo() }
        assertEquals(before, store.document, "one undo step, and nothing written before the pick")
    }

    private companion object {
        const val BLUE = "#0000FF"
        const val RED = "#FF0000"
        const val GREEN = "#00FF00"
    }
}
