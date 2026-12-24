package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A corner drag that wraps the text keeps going when the taller frame brings back the side handles (#191). */
@OptIn(ExperimentalTestApi::class)
class TextFrameResizeDragTest {

    private val doc = DeckDocument(
        id = "resize-drag",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 1200.0, h = 20.0),
                        text = TextPayload(value = RichTextValue.Plain("EYEBROW / PROVISIONAL")),
                    ),
                ),
            ),
        ),
    )

    /** One 20-unit line down to 600 units of width, then the text wraps into a 200-unit block. */
    private val wrapsBelow600 = DocumentTextHeightMeasurer { _, width -> if (width < 600.0) 200.0 else 20.0 }

    @Test
    fun `the drag survives the side handles coming back and commits the wrapped frame`() = runComposeUiTest {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply { textHeightMeasurer = wrapsBelow600 }
        c.selectLocation("s1", 0)
        c.selectNode("t")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-stage-resize-handle-t-E", useUnmergedTree = true).assertDoesNotExist()

        val px = density.density
        onNodeWithTag("ciacola-stage-resize-handle-t-SE", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(-40f * px, 0f)) } // 800 units to the left: 400 wide, wrapped
            release()
        }
        waitForIdle()

        val frame = store.document.slides.single().nodes.single().frame
        assertEquals(400.0, frame?.w, "the drag committed its width")
        assertEquals(200.0, frame?.h, "and grew to the wrapped text")
        onNodeWithTag("ciacola-stage-resize-handle-t-E", useUnmergedTree = true).assertExists()
    }

    /** A text box 100 units tall that takes a second line below 600 units of width. */
    private val boxWrapsBelow600 = DocumentTextHeightMeasurer { _, width -> if (width < 600.0) 200.0 else 100.0 }

    private val box = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 600.0, y = 400.0, w = 800.0),
        text = TextPayload(value = RichTextValue.Plain("A text box that wraps"), layout = TextLayouts.BOX),
    )

    /** Drags [handle] of [node] by [delta] stage units, and returns the node that the drag committed. */
    private fun ComposeUiTest.dragBox(node: NodeSpec, handle: String, delta: Offset): NodeSpec {
        val store = DeckDocumentStore(doc.copy(slides = listOf(SlideSpec(id = "s1", nodes = listOf(node)))), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply { textHeightMeasurer = boxWrapsBelow600 }
        c.selectLocation("s1", 0)
        c.selectNode("t")
        // The stage reports the box as it is before the drag: one line, 100 units tall.
        val registry = StageInspectionRegistry()
        val measured = Rect(600f, 400f, 1400f, 500f)
        registry.record(StageNodeSnapshot(elementId = "t", kind = "Text", label = "t", sceneIndex = 0, beatIndex = 0, stageBounds = measured))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
        val step = delta * (density.density * 0.5f / 10f)
        onNodeWithTag("ciacola-stage-resize-handle-t-$handle", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
            release()
        }
        waitForIdle()
        return store.document.slides.single().nodes.single()
    }

    /** Where the top corner of [node] at the normalised position [nx] draws when its text is [height] tall. */
    private fun topCorner(node: NodeSpec, nx: Double, height: Double): Offset {
        val frame = node.frame!!
        val x = frame.x!!
        val y = frame.y!!
        val w = frame.w!!
        val layout = Rect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + height).toFloat())
        val p = NodeDrawTransform.matrix(node, layout).mapPoint(w * nx, 0.0)
        return Offset(p.x.toFloat(), p.y.toFloat())
    }

    private fun assertWrappedInPlace(before: NodeSpec, after: NodeSpec, nx: Double, what: String) {
        assertEquals(500.0, after.frame?.w ?: 0.0, 1.0, "$what: the width follows the pointer")
        assertNull(after.frame?.h, "$what: a text box stores no height")
        val expected = topCorner(before, nx, height = 100.0)
        val actual = topCorner(after, nx, height = 200.0)
        // The frame is written in half units, so the corner can be a little off.
        assertTrue((expected - actual).getDistance() <= 1f, "$what: the fixed corner was at $expected and is now at $actual")
    }

    @Test
    fun `a turned text box keeps its fixed edge when a side drag wraps its text`() = runComposeUiTest {
        val turned = box.copy(rotation = 30.0)
        val a = Math.toRadians(30.0)
        // 300 units to the left along the box's own x axis.
        val after = dragBox(turned, "E", Offset((-300 * cos(a)).toFloat(), (-300 * sin(a)).toFloat()))
        assertWrappedInPlace(turned, after, nx = 0.0, "E")
    }

    @Test
    fun `a turned text box keeps its right edge when a drag of its left side wraps its text`() = runComposeUiTest {
        val turned = box.copy(rotation = 30.0)
        val a = Math.toRadians(30.0)
        val after = dragBox(turned, "W", Offset((300 * cos(a)).toFloat(), (300 * sin(a)).toFloat()))
        assertWrappedInPlace(turned, after, nx = 1.0, "W")
    }

    @Test
    fun `a level text box with its own scale keeps its top edge when a side drag wraps its text`() = runComposeUiTest {
        val scaled = box.copy(scale = ScaleValue.Uniform(0.5))
        // It draws at half its size, so 150 units on the stage are 300 of its own.
        val after = dragBox(scaled, "E", Offset(-150f, 0f))
        assertWrappedInPlace(scaled, after, nx = 0.0, "E")
    }
}
