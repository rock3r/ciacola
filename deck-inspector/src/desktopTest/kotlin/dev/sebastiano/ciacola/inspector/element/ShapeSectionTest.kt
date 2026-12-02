package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Shape section: geometry, corner radius and line heads (#154). */
@OptIn(ExperimentalTestApi::class)
class ShapeSectionTest {

    private fun setup(select: String): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "shape-doc",
            title = "Shapes",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(
                            id = "card",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 200.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 12.0),
                        ),
                        NodeSpec(
                            id = "arrow",
                            frame = FrameSpec(x = 600.0, y = 100.0, w = 200.0, h = 50.0),
                            shape = ShapePayload(
                                geometry = ShapeGeometry.Path("M 0 10 L 200 10"),
                                stroke = StrokeSpec(color = "accent", width = 4.0),
                                heads = LineHeads(end = HeadStyle.Filled),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode(select)
        return store to controller
    }

    private fun DeckDocumentStore.shape(id: String) = document.slides.single().nodes.first { it.id == id }.shape!!

    @Test
    fun aRectangleShowsItsGeometryAndEditsItsCornerRadiusInOneUndo() = runComposeUiTest {
        val (store, c) = setup("card")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-inspector-shape-section").assertExists()
        onNodeWithTag("ciacola-doc-shape-geometry-rect", useUnmergedTree = true).assertExists()
        val radius = onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-corner-radius", useUnmergedTree = true)
        radius.performClick()
        radius.performTextReplacement("32")
        radius.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(32.0, store.shape("card").cornerRadius)
        store.undo()
        assertEquals(12.0, store.shape("card").cornerRadius, "one undo step")
    }

    @Test
    fun choosingEllipseChangesTheGeometryAndHidesTheCornerRadius() = runComposeUiTest {
        val (store, c) = setup("card")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-geometry-ellipse", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(ShapeGeometry.Ellipse, store.shape("card").geometry)
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-corner-radius", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aPathSaysItsPointsAreNotEditableAndEditsItsHeads() = runComposeUiTest {
        val (store, c) = setup("arrow")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-path-notice", useUnmergedTree = true).assertExists()
        // The head pickers open from the pointer, as every combo box does.
        onNodeWithTag("ciacola-doc-shape-head-start", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Open").performClick()
        waitForIdle()
        assertEquals(LineHeads(start = HeadStyle.Open, end = HeadStyle.Filled), store.shape("arrow").heads)
    }
}
