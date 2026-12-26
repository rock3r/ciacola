package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Fill row names a gradient or an image. `None` is only for an element without a fill. */
@OptIn(ExperimentalTestApi::class)
class FillRowKindTest {

    private val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#FF0000"), GradientStop(1.0, "#0000FF"))))
    private val image = Fill.Image(ImageFillSpec(src = "photo.png"))
    private val frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)

    private fun shape(fill: Fill?, id: String = "shape") =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = fill))

    private fun text(fill: Fill) =
        NodeSpec(id = "text", frame = frame, text = TextPayload(value = RichTextValue.Plain("words"), surface = SurfaceSpec(fill = fill)))

    private fun ComposeUiTest.show(vararg nodes: NodeSpec): DeckDocumentStore {
        val deck = DeckDocument(id = "fills", slides = listOf(SlideSpec(id = "s1", nodes = nodes.toList())))
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.assertFill(row: String, name: String) {
        onNodeWithTag("ciacola-$row-value-name", useUnmergedTree = true).assertTextEquals(name)
    }

    @Test
    fun `a shape with a gradient shows its kind and its colours`() = runComposeUiTest {
        show(shape(gradient))
        assertFill("doc-shape-fill", "Gradient")
        val swatch = onNodeWithTag("ciacola-doc-shape-fill-swatch", useUnmergedTree = true).captureToImage().toPixelMap()
        val left = swatch[swatch.width / 4, swatch.height / 2]
        val right = swatch[swatch.width * 3 / 4, swatch.height / 2]
        assertTrue(left.red > left.blue, "the first colour is on the left: $left")
        assertTrue(right.blue > right.red, "the last colour is on the right: $right")
    }

    @Test
    fun `a shape with an image shows its kind`() = runComposeUiTest {
        show(shape(image))
        assertFill("doc-shape-fill", "Image")
        onNodeWithTag("ciacola-doc-shape-fill-swatch-unset", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `the surface of a text shows its kind`() {
        for ((fill, name) in listOf(gradient to "Gradient", image to "Image")) runComposeUiTest {
            show(text(fill))
            assertFill("doc-surface-fill", name)
        }
    }

    @Test
    fun `a picked colour replaces the gradient`() = runComposeUiTest {
        val store = show(shape(gradient))
        assertFill("doc-shape-fill", "Gradient")
        onNodeWithTag("ciacola-doc-shape-fill-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-fill-token-foreground", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals<Fill?>(Fill.Solid("foreground"), store.document.slides.single().nodes.single().shape?.fill)
        assertFill("doc-shape-fill", "Foreground")
    }

    @Test
    fun `no fill and different fills read as before`() {
        runComposeUiTest {
            show(shape(null))
            assertFill("doc-shape-fill", "None")
        }
        runComposeUiTest {
            show(shape(gradient, "a"), shape(image, "b"))
            assertFill("doc-shape-fill", "Mixed")
        }
    }
}
