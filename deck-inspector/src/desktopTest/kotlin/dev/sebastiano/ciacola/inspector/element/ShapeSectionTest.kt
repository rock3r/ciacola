package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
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
import dev.sebastiano.ciacola.document.JsonMergePatch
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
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

    private fun strokeChange(beat: Int, color: String, width: Double) = Build.Change(
        beat = beat,
        set = buildJsonObject {
            put("shape", buildJsonObject { put("stroke", buildJsonObject { put("color", color); put("width", width) }) })
        },
    )

    private fun DeckDocumentStore.strokeAt(id: String, beat: Int) =
        JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.first { it.id == id }, beat).shape?.stroke

    @Test
    fun aCapChangeOnAllBuildsNeverChangesHowAnyBuildDraws() {
        // The strokes only come from the builds: red 3 px on build 1, blue 8 px on build 2. The
        // "becomes" rectangle has no stroke and turns into a line (drawn with the default) on build 1.
        val builds = listOf(strokeChange(1, "#FF0000", 3.0), strokeChange(2, "#0000FF", 8.0))
        val toLine = Build.Change(
            beat = 1,
            set = buildJsonObject { put("shape", buildJsonObject { put("geometry", "line") }) },
        )
        val doc = DeckDocument(
            id = "cap-builds",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "path",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Path("M 0 0 L 200 100"), fill = Fill.Solid("accent")),
                            builds = builds,
                        ),
                        NodeSpec(
                            id = "becomes",
                            frame = FrameSpec(x = 100.0, y = 300.0, w = 200.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                            builds = listOf(toLine),
                        ),
                        NodeSpec(
                            id = "stroked",
                            frame = FrameSpec(x = 400.0, y = 300.0, w = 200.0, h = 4.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#FFFFFF", width = 2.0)),
                            builds = builds,
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNodes(setOf("path", "becomes", "stroked"), primaryId = "path")
        c.editAllBuilds = true
        assertTrue(c.setShapeStrokeCap("butt"), "the edit is accepted")
        // A base with a stroke takes the cap for every build; each build keeps its colour and width.
        assertEquals(StrokeSpec(color = "#FFFFFF", width = 2.0, cap = "butt"), store.strokeAt("stroked", 0))
        assertEquals(StrokeSpec(color = "#FF0000", width = 3.0, cap = "butt"), store.strokeAt("stroked", 1))
        assertEquals(StrokeSpec(color = "#0000FF", width = 8.0, cap = "butt"), store.strokeAt("stroked", 2))
        // A base without a stroke stays without one, so nothing changes how the base draws.
        assertEquals(null, store.strokeAt("path", 0))
        assertEquals(StrokeSpec(color = "#FF0000", width = 3.0, cap = "butt"), store.strokeAt("path", 1))
        assertEquals("#0000FF", store.strokeAt("path", 2)?.color, "build 2 keeps its own stroke")
        assertEquals(8.0, store.strokeAt("path", 2)?.width)
        assertEquals(null, store.strokeAt("becomes", 0), "the rectangle base gets no stroke")
        assertEquals(LineShapeDefaults.STROKE.copy(cap = "butt"), store.strokeAt("becomes", 1), "the line keeps its default stroke")
        store.undo()
        assertEquals(StrokeSpec(color = "#FFFFFF", width = 2.0), store.strokeAt("stroked", 0), "one undo step")
    }

    @Test
    fun aGeometryChangeOnAllBuildsKeepsEachBuildsOwnStroke() {
        // A line without a stroke in its base: build 1 draws it red 3 px, build 2 clears the stroke.
        val clearStroke = Build.Change(
            beat = 2,
            set = buildJsonObject { put("shape", buildJsonObject { put("stroke", JsonNull) }) },
        )
        val doc = DeckDocument(
            id = "geometry-builds",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "line",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Line),
                            builds = listOf(strokeChange(1, "#FF0000", 3.0), clearStroke),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 2)
        c.selectNode("line")
        c.editAllBuilds = true
        assertTrue(c.setShapeGeometry(ShapeGeometry.Rect), "the edit is accepted")
        fun geometryAt(beat: Int) =
            JsonMergePatch.resolveNodeAtBeat(store.document.slides.single().nodes.single(), beat).shape?.geometry
        for (beat in 0..2) assertEquals(ShapeGeometry.Rect, geometryAt(beat), "build $beat is a rectangle")
        // Each build keeps the stroke it drew with: the default where the line had none, red on build 1.
        assertEquals(LineShapeDefaults.STROKE, store.strokeAt("line", 0))
        assertEquals(StrokeSpec(color = "#FF0000", width = 3.0), store.strokeAt("line", 1), "build 1 keeps its red stroke")
        assertEquals(LineShapeDefaults.STROKE, store.strokeAt("line", 2))
        store.undo()
        assertEquals(ShapeGeometry.Line, geometryAt(2), "one undo step")
    }

    private val clearStrokeOnBuild2 = Build.Change(
        beat = 2,
        set = buildJsonObject { put("shape", buildJsonObject { put("stroke", JsonNull) }) },
    )

    /** One line with [base] and [builds] on a three-build slide, parked on build 2 with All builds on. */
    private fun lineWithBuilds(base: ShapePayload, builds: List<Build>): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "line-builds",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(NodeSpec(id = "line", frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0), shape = base, builds = builds)),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 2)
        c.selectNode("line")
        c.editAllBuilds = true
        return store to c
    }

    @Test
    fun aCapChangeOnAllBuildsReachesABuildThatClearsTheStroke() {
        val white = StrokeSpec(color = "#FFFFFF", width = 2.0)
        val (store, c) = lineWithBuilds(ShapePayload(geometry = ShapeGeometry.Line, stroke = white), listOf(clearStrokeOnBuild2))
        assertTrue(c.setShapeStrokeCap("square"), "the edit is accepted")
        assertEquals(white.copy(cap = "square"), store.strokeAt("line", 0))
        assertEquals(LineShapeDefaults.STROKE.copy(cap = "square"), store.strokeAt("line", 2), "build 2 draws its default stroke with the cap")
    }

    @Test
    fun aWidthChangeOnAllBuildsKeepsEachBuildsOwnColour() = runComposeUiTest {
        val (store, c) = lineWithBuilds(
            ShapePayload(geometry = ShapeGeometry.Line),
            listOf(strokeChange(1, "#FF0000", 3.0), clearStrokeOnBuild2),
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val width = onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-stroke-width", useUnmergedTree = true)
        width.performClick()
        width.performTextReplacement("6")
        width.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        // Only the width changes: build 1 stays red, and the other builds keep the default colour.
        assertEquals(LineShapeDefaults.STROKE.copy(width = 6.0), store.strokeAt("line", 0))
        assertEquals(StrokeSpec(color = "#FF0000", width = 6.0), store.strokeAt("line", 1), "build 1 keeps its red")
        assertEquals(LineShapeDefaults.STROKE.copy(width = 6.0), store.strokeAt("line", 2))
        store.undo()
        assertEquals(StrokeSpec(color = "#FF0000", width = 3.0), store.strokeAt("line", 1), "one undo step")
    }

    @Test
    fun clearingAStrokeWhoseWidthALaterBuildChangesIsAccepted() = runComposeUiTest {
        val widthOnBuild1 = Build.Change(
            beat = 1,
            set = buildJsonObject { put("shape", buildJsonObject { put("stroke", buildJsonObject { put("width", 9.0) }) }) },
        )
        val (store, c) = lineWithBuilds(
            ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), stroke = StrokeSpec(color = "#FF0000", width = 3.0)),
            listOf(widthOnBuild1, strokeChange(2, "#0000FF", 8.0)),
        )
        c.selectLocation("s1", 0)
        c.selectNode("line")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-stroke-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-stroke-clear", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(emptyList(), store.lastRejectedEditErrors, "the edit is accepted")
        assertEquals(null, store.strokeAt("line", 0))
        assertEquals(null, store.strokeAt("line", 1), "a width alone is no stroke")
        assertEquals(StrokeSpec(color = "#0000FF", width = 8.0), store.strokeAt("line", 2), "build 2 has its own colour")
        store.undo()
        assertEquals(StrokeSpec(color = "#FF0000", width = 9.0), store.strokeAt("line", 1), "one undo step")
    }

    @Test
    fun aStrokeEditOnAllBuildsAddsNoStrokeToALaterBuildThatDrawsNone() {
        // A filled rectangle without a stroke is a line on build 1 and a rectangle again on build 2.
        fun geometryChange(beat: Int, key: String) = Build.Change(
            beat = beat,
            set = buildJsonObject { put("shape", buildJsonObject { put("geometry", key) }) },
        )
        val (store, c) = lineWithBuilds(
            ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
            listOf(geometryChange(1, "line"), geometryChange(2, "rect")),
        )
        c.selectLocation("s1", 1)
        c.selectNode("line")
        assertTrue(c.setShapeStrokeCap("butt"), "the edit is accepted")
        assertEquals(null, store.strokeAt("line", 0))
        assertEquals(LineShapeDefaults.STROKE.copy(cap = "butt"), store.strokeAt("line", 1), "the line keeps its default stroke")
        assertEquals(null, store.strokeAt("line", 2), "the rectangle on build 2 gets no outline")
    }

    @Test
    fun aStrokeColourOnAllBuildsKeepsEachBuildsOwnWidth() = runComposeUiTest {
        val (store, c) = lineWithBuilds(
            ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#FF0000", width = 3.0)),
            listOf(strokeChange(1, "#0000FF", 8.0)),
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-stroke-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-stroke-token-foreground", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(StrokeSpec(color = "foreground", width = 3.0), store.strokeAt("line", 0), "the base keeps its width")
        assertEquals(StrokeSpec(color = "foreground", width = 8.0), store.strokeAt("line", 1))
        store.undo()
        assertEquals(StrokeSpec(color = "#FF0000", width = 3.0), store.strokeAt("line", 0), "one undo step")
        assertEquals(StrokeSpec(color = "#0000FF", width = 8.0), store.strokeAt("line", 1))
    }

    @Test
    fun aStrokeColourOnSeveralShapesKeepsEachShapesOwnWidth() {
        val (store, c) = setup("thick")
        assertTrue(c.setShapeStrokeColor("#00FF00", c.nodeEditTarget(listOf("thick", "arrow", "card"))))
        assertEquals(StrokeSpec(color = "#00FF00", width = 8.0), store.shape("thick").stroke)
        assertEquals(StrokeSpec(color = "#00FF00", width = 4.0), store.shape("arrow").stroke)
        assertEquals(StrokeSpec(color = "#00FF00", width = 2.0), store.shape("card").stroke, "a shape without a stroke gets one")
    }

    @Test
    fun aStrokeColourOnAllBuildsRemovesABuildThatOnlyChangedTheColour() {
        val (store, c) = lineWithBuilds(
            ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#FF0000", width = 3.0)),
            listOf(Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(listOf("shape", "stroke", "color"), JsonPrimitive("#0000FF")))),
        )
        assertTrue(c.setShapeStrokeColor("#00FF00", c.nodeEditTarget(listOf("line"))))
        assertEquals(emptyList(), store.document.slides.single().nodes.single().builds)
    }

    private val rect = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 12.0)
    private val ellipse = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("accent"), cornerRadius = 7.0)
    private val line = ShapePayload(geometry = ShapeGeometry.Line, fill = Fill.Solid("accent"))

    /** One node for each of [shapes], all selected. The first one is the primary one. */
    private fun selected(vararg shapes: Pair<String, ShapePayload>): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val nodes = shapes.mapIndexed { i, (id, shape) ->
            NodeSpec(id = id, frame = FrameSpec(x = 100.0, y = 100.0 + 200.0 * i, w = 200.0, h = 100.0), shape = shape)
        }
        val doc = DeckDocument(id = "mixed-shapes", slides = listOf(SlideSpec(id = "s1", nodes = nodes)))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(shapes.map { it.first }.toSet(), primaryId = shapes.first().first)
        return store to c
    }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.pickForeground(row: String) {
        onNodeWithTag("ciacola-$row-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-$row-token-foreground", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun theCornerRadiusShowsAndEditsTheRectanglesWhenAnEllipseIsFirst() = runComposeUiTest {
        val (store, c) = selected("ellipse" to ellipse, "a" to rect, "b" to rect)
        show(c)
        val radius = onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-corner-radius", useUnmergedTree = true)
        radius.assertTextEquals("12")
        radius.performClick()
        radius.performTextReplacement("32")
        radius.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(32.0, 32.0), listOf("a", "b").map { store.shape(it).cornerRadius })
        assertEquals(ellipse, store.shape("ellipse"), "the ellipse keeps its hidden radius")
        runOnIdle { store.undo() }
        assertEquals(listOf(rect, rect), listOf("a", "b").map { store.shape(it) }, "one undo step")
    }

    @Test
    fun resettingTheCornerRadiusLeavesTheEllipseAlone() = runComposeUiTest {
        val (store, c) = selected("a" to rect, "ellipse" to ellipse)
        show(c)
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-corner-radius", useUnmergedTree = true).performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(null, store.shape("a").cornerRadius)
        assertEquals(7.0, store.shape("ellipse").cornerRadius)
    }

    @Test
    fun theFillShowsAndEditsTheOtherShapesWhenALineIsFirst() = runComposeUiTest {
        val (store, c) = selected("line" to line, "a" to rect, "b" to ellipse)
        show(c)
        onNodeWithTag("ciacola-doc-shape-fill-value-name", useUnmergedTree = true).assertTextEquals("Accent")
        pickForeground("doc-shape-fill")
        assertEquals(listOf(Fill.Solid("foreground"), Fill.Solid("foreground")), listOf("a", "b").map { store.shape(it).fill })
        assertEquals(line, store.shape("line"), "the line keeps its hidden fill")
        runOnIdle { store.undo() }
        assertEquals(listOf(rect, ellipse), listOf("a", "b").map { store.shape(it) }, "one undo step")
    }

    @Test
    fun aFillThatDiffersReadsMixed() = runComposeUiTest {
        val (_, c) = selected("a" to rect, "b" to ellipse.copy(fill = Fill.Solid("foreground")))
        show(c)
        onNodeWithTag("ciacola-doc-shape-fill-value-name", useUnmergedTree = true).assertTextEquals("Mixed")
    }

    @Test
    fun theHeadsShowForALineThatIsNotFirst() = runComposeUiTest {
        val (_, c) = selected("a" to rect, "line" to line.copy(heads = LineHeads(end = HeadStyle.Filled)))
        show(c)
        onNodeWithTag("ciacola-doc-shape-head-end", useUnmergedTree = true).assertExists()
        onNodeWithText("Filled", useUnmergedTree = true).assertExists()
    }

    @Test
    fun clearingTheStrokeKeepsTheStrokeOfASelectedLine() = runComposeUiTest {
        val red = StrokeSpec(color = "#FF0000", width = 3.0)
        val (store, c) = selected("line" to line.copy(stroke = red), "a" to rect.copy(stroke = red))
        show(c)
        onNodeWithTag("ciacola-doc-shape-stroke-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-shape-stroke-clear", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(null, store.shape("a").stroke)
        assertEquals(red, store.shape("line").stroke, "a line draws only with its stroke")
    }

    @Test
    fun aHeadGoesOnlyToLinesAndPaths() {
        val path = ShapePayload(geometry = ShapeGeometry.Path("M 0 0 L 200 100"))
        val (store, c) = selected("line" to line, "path" to path, "a" to rect, "ellipse" to ellipse)
        assertTrue(c.setShapeHead(start = false, HeadStyle.Open))
        assertEquals(listOf(HeadStyle.Open, HeadStyle.Open), listOf("line", "path").map { store.shape(it).heads?.end })
        assertEquals(rect, store.shape("a"), "a rectangle draws no heads, so it stores none")
        assertEquals(ellipse, store.shape("ellipse"))
        store.undo()
        assertEquals(line, store.shape("line"), "one undo step")
        assertEquals(path, store.shape("path"))
    }

    @Test
    fun aCapGoesOnlyToLinesAndPaths() {
        val stroke = StrokeSpec(color = "#FF0000", width = 3.0)
        val (store, c) = selected("line" to line.copy(stroke = stroke), "a" to rect.copy(stroke = stroke))
        assertTrue(c.setShapeStrokeCap("butt"))
        assertEquals("butt", store.shape("line").stroke?.cap)
        assertEquals(stroke, store.shape("a").stroke, "a rectangle has no Cap row")
    }

    @Test
    fun aSingleShapeStillShowsAndEditsItsOwnRows() = runComposeUiTest {
        val (store, c) = selected("a" to rect)
        show(c)
        onNodeWithTag("ciacola-doc-shape-fill-value-name", useUnmergedTree = true).assertTextEquals("Accent")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-shape-corner-radius", useUnmergedTree = true).assertTextEquals("12")
        for (tag in listOf("ciacola-doc-shape-head-start", "ciacola-doc-shape-stroke-cap")) {
            onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
        }
        pickForeground("doc-shape-fill")
        assertEquals(rect.copy(fill = Fill.Solid("foreground")), store.shape("a"))
        runOnIdle { store.undo() }
        assertEquals(rect, store.shape("a"))
        assertFalse(store.canUndo, "one undo step")
    }
}
