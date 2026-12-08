package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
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
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.LineShapeDefaults
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
                        // A line with a fill and no stroke: a line draws only with its stroke.
                        NodeSpec(
                            id = "line",
                            frame = FrameSpec(x = 100.0, y = 400.0, w = 280.0, h = 180.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Line, fill = Fill.Solid("accent")),
                        ),
                        NodeSpec(
                            id = "thick",
                            frame = FrameSpec(x = 500.0, y = 400.0, w = 280.0, h = 4.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#FF0000", width = 8.0)),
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

    @Test
    fun aLineShowsNoFillButItsStrokeWidthAndCap() = runComposeUiTest {
        val (store, c) = setup("line")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-fill-row", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-shape-stroke-row", useUnmergedTree = true).assertExists()
        // The line draws with the default stroke, so its width shows and edits.
        val width = onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-stroke-width", useUnmergedTree = true)
        width.assertTextEquals("4")
        onNodeWithTag("ciacola-doc-shape-stroke-cap-butt", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(StrokeSpec(color = "accent", width = 4.0, cap = "butt"), store.shape("line").stroke)
    }

    @Test
    fun choosingLineDrawsTheDefaultStrokeAndChoosingRectangleGivesTheShapeBack() = runComposeUiTest {
        val (store, c) = setup("card")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val before = store.shape("card")
        onNodeWithTag("ciacola-doc-shape-fill-row", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-shape-geometry-line", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(ShapeGeometry.Line, store.shape("card").geometry)
        assertEquals(LineShapeDefaults.STROKE, store.shape("card").effectiveStroke, "the line draws with the default stroke")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-stroke-width", useUnmergedTree = true).assertTextEquals("4")
        assertEquals(before.fill, store.shape("card").fill, "the hidden fill is kept")
        onNodeWithTag("ciacola-doc-shape-fill-row", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-shape-stroke-cap", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-shape-geometry-rect", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(before, store.shape("card"), "rectangle → line → rectangle gives the shape back")
        store.undo()
        assertEquals(ShapeGeometry.Line, store.shape("card").geometry, "one undo step per geometry change")
        store.undo()
        assertEquals(before, store.shape("card"))
    }

    @Test
    fun aCapChangeKeepsEachSelectedShapesOwnStroke() {
        val (store, c) = setup("line")
        c.selectNodes(setOf("line", "thick", "card"), primaryId = "line")
        c.setShapeStrokeCap("square")
        assertEquals(StrokeSpec(color = "accent", width = 4.0, cap = "square"), store.shape("line").stroke, "the drawn stroke, with the cap")
        assertEquals(StrokeSpec(color = "#FF0000", width = 8.0, cap = "square"), store.shape("thick").stroke, "only the cap changes")
        assertEquals(null, store.shape("card").stroke, "a rectangle without a stroke gets none")
        store.undo()
        assertEquals(StrokeSpec(color = "#FF0000", width = 8.0), store.shape("thick").stroke, "one undo step")
    }

    @Test
    fun aCapChangeOnAllBuildsGivesABaseWithoutAStrokeAColour() {
        // The stroke only comes from build 1: an "All builds" cap edit also reaches the base.
        val doc = DeckDocument(
            id = "cap-builds",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "box",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Path("M 0 0 L 200 100"), fill = Fill.Solid("accent")),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    set = buildJsonObject {
                                        put("shape", buildJsonObject {
                                            put("stroke", buildJsonObject { put("color", "#00FF00"); put("width", 3.0) })
                                        })
                                    },
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNode("box")
        c.editAllBuilds = true
        assertTrue(c.setShapeStrokeCap("butt"), "the edit is accepted")
        assertEquals(StrokeSpec(color = "#00FF00", width = 3.0, cap = "butt"), store.shape("box").stroke, "the base gets a full stroke")
    }
}
