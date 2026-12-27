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
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** What a move or a resize on the stage snaps to: only what is visible and stays still during the gesture. */
@OptIn(ExperimentalTestApi::class)
class StageSmartGuideTargetsTest {

    private fun shape(id: String, frame: FrameSpec, weight: Double? = null, opacity: Double = 1.0) =
        NodeSpec(id = id, frame = frame, weight = weight, opacity = opacity, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun row(frame: FrameSpec, vararg children: NodeSpec, align: String? = null, justify: String? = null) =
        NodeSpec(id = "row", frame = frame, row = ContainerPayload(children = children.toList(), gap = 20.0, alignItems = align, justify = justify))

    private fun controller(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "snap-targets", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
    }

    private fun DocumentElementInspectorController.frame(id: String): FrameSpec =
        assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id)?.frame)

    private fun StageInspectionRegistry.measure(id: String, bounds: Rect, alpha: Float = 1f, liveAlpha: (() -> Float)? = null) = record(
        StageNodeSnapshot(elementId = id, kind = "Shape", label = id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds, effectiveAlpha = alpha),
        alphaProvider = liveAlpha,
    )

    /** Mounts the stage at half a dp per stage unit, so an edge snaps within 10 stage units or less. */
    private fun ComposeUiTest.mount(c: DocumentElementInspectorController, registry: StageInspectionRegistry) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
                }
            }
        }
        waitForIdle()
    }

    /** Drags from [from] by [dx], both in stage units. */
    private fun ComposeUiTest.drag(from: Offset, dx: Float) {
        val px = density.density * 0.5f
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
            moveTo(from * px)
            press()
            repeat(8) { moveBy(Offset(dx * px / 8f, 0f)) }
            release()
        }
        waitForIdle()
    }

    /** Selects "a" in [row], drags its [handle] by ([dx], [dy]) stage units and returns its new frame. */
    private fun resizedInRow(row: NodeSpec, measured: Map<String, Rect>, handle: String, dx: Float, dy: Float): FrameSpec {
        val c = controller(row)
        c.selectNode("a")
        runComposeUiTest {
            val registry = StageInspectionRegistry()
            for ((id, bounds) in measured) registry.measure(id, bounds)
            mount(c, registry)
            val step = Offset(dx, dy) * (density.density * 0.5f / 10f)
            onNodeWithTag("ciacola-stage-resize-handle-a-$handle", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press()
                repeat(10) { moveBy(step) }
            }
            waitForIdle()
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
            waitForIdle()
        }
        return c.frame("a")
    }

    private val fixed = FrameSpec(x = 200.0, y = 100.0, w = 1000.0, h = 600.0)
    private val hugging = FrameSpec(x = 200.0, y = 100.0)
    private val a = shape("a", FrameSpec(w = 100.0, h = 100.0))

    @Test
    fun `a text does not snap to its own mark`() = runComposeUiTest {
        val c = controller(
            NodeSpec(
                id = "text",
                frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0),
                text = TextPayload(value = RichTextValue.Plain("Some marked words"), size = 40.0),
            ),
            NodeSpec(id = "mark", mark = MarkPayload(anchor = "text", start = 5, end = 11)),
        )
        val registry = StageInspectionRegistry()
        registry.measure("text", Rect(100f, 100f, 500f, 200f))
        registry.measure("mark", Rect(300f, 110f, 360f, 150f))
        mount(c, registry)
        // The left edge ends 2 units before the place that the mark had when the drag started.
        drag(from = Offset(130f, 120f), dx = 198f)
        assertEquals(298.0, c.frame("text").x)
    }

    @Test
    fun `a connector is not a target`() {
        val left = shape("left", FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0))
        val right = shape("right", FrameSpec(x = 900.0, y = 100.0, w = 200.0, h = 100.0))
        val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "left", to = "right"))
        val bounds = mapOf(
            "left" to Rect(100f, 100f, 300f, 200f),
            "right" to Rect(900f, 100f, 1100f, 200f),
            "link" to Rect(0f, 0f, 1920f, 1080f),
        )
        val space = buildStageSmartGuideSpace(
            controller = controller(left, right, link),
            nodes = listOf(left, right, link),
            nodeRect = { bounds[it.id] },
            alphaOf = { 1f },
            movingIds = setOf("left"),
            stageWidth = 1920f,
            stageHeight = 1080f,
        )
        assertEquals(listOf(bounds.getValue("right")), space.targets)
    }

    @Test
    fun `a resize in a row does not snap to the old place of the next child`() {
        val row = row(fixed, a, shape("b", FrameSpec(w = 80.0, h = 100.0)))
        val measured = mapOf(
            "row" to Rect(200f, 100f, 1200f, 700f),
            "a" to Rect(200f, 100f, 300f, 200f),
            "b" to Rect(320f, 100f, 400f, 200f),
        )
        // The right edge ends 2 units before the centre that "b" had at the start, but "b" moved along with it.
        assertEquals(158.0, resizedInRow(row, measured, "E", 58f, 0f).w)
        // The width of "b" is still one to match.
        assertEquals(80.0, resizedInRow(row, measured, "E", -18f, 0f).w)
    }

    @Test
    fun `a resize does not stick to the edge of the row that grows with it`() {
        val row = row(hugging, shape("b", FrameSpec(w = 80.0, h = 100.0)), a)
        val measured = mapOf(
            "row" to Rect(200f, 100f, 400f, 200f),
            "b" to Rect(200f, 100f, 280f, 200f),
            "a" to Rect(300f, 100f, 400f, 200f),
        )
        assertEquals(104.0, resizedInRow(row, measured, "E", 4f, 0f).w)
    }

    @Test
    fun `a resize does not match the width that a weighted child had`() {
        val row = row(fixed.copy(w = 320.0), a, shape("b", FrameSpec(h = 100.0), weight = 1.0))
        val measured = mapOf(
            "row" to Rect(200f, 100f, 520f, 700f),
            "a" to Rect(200f, 100f, 300f, 200f),
            "b" to Rect(320f, 100f, 520f, 200f),
        )
        assertEquals(197.0, resizedInRow(row, measured, "E", 97f, 0f).w)
    }

    @Test
    fun `a resize matches a width of its own in a weighted container`() {
        val fixedChild = shape("fixed", FrameSpec(w = 180.0, h = 100.0))
        val inner = NodeSpec(id = "inner", stack = ContainerPayload(children = listOf(shape("fills", FrameSpec(h = 100.0)), fixedChild)))
        val stack = NodeSpec(id = "stack", weight = 1.0, stack = ContainerPayload(children = listOf(inner)))
        val row = row(fixed.copy(w = 400.0), a, stack)
        val measured = mapOf(
            "row" to Rect(200f, 100f, 600f, 700f),
            "a" to Rect(200f, 100f, 300f, 200f),
            "stack" to Rect(320f, 100f, 600f, 200f),
            "inner" to Rect(320f, 100f, 600f, 200f),
            "fills" to Rect(320f, 100f, 600f, 200f),
            "fixed" to Rect(320f, 100f, 500f, 200f),
        )
        assertEquals(180.0, resizedInRow(row, measured, "E", 77f, 0f).w)
        val reflow = controller(row).resizeReflow(setOf("a")).getValue(WeightedSide.Width)
        assertEquals(setOf("stack", "inner", "fills"), reflow.shared)
    }

    @Test
    fun `a text box in a weighted container keeps the size of its text`() {
        fun words(id: String, layout: String?, w: Double? = null, weight: Double? = null) = NodeSpec(
            id = id,
            frame = w?.let { FrameSpec(w = it) },
            weight = weight,
            text = TextPayload(RichTextValue.Plain("Words"), layout = layout),
        )
        val children = listOf(words("line", TextLayouts.BOX), words("wide", TextLayouts.BOX, w = 120.0), words("area", TextLayouts.AREA))
        val stack = NodeSpec(id = "stack", weight = 1.0, stack = ContainerPayload(children = children))
        val measured = mapOf(
            "row" to Rect(200f, 100f, 600f, 700f),
            "a" to Rect(200f, 100f, 300f, 200f),
            "stack" to Rect(320f, 100f, 600f, 200f),
            "line" to Rect(320f, 100f, 500f, 140f),
        )
        val inRow = row(fixed.copy(w = 400.0), a, stack)
        assertEquals(180.0, resizedInRow(inRow, measured, "E", 77f, 0f).w)
        assertEquals(setOf("stack", "area"), controller(inRow).resizeReflow(setOf("a")).getValue(WeightedSide.Width).shared)
        val inColumn = NodeSpec(id = "column", frame = fixed, column = ContainerPayload(children = listOf(a, stack)))
        assertEquals(setOf("stack", "area"), controller(inColumn).resizeReflow(setOf("a")).getValue(WeightedSide.Height).shared)
        // A box with a weight gets its share of the space, like any other element.
        val share = row(fixed, a, words("share", TextLayouts.BOX, weight = 1.0))
        assertEquals(setOf("share"), controller(share).resizeReflow(setOf("a")).getValue(WeightedSide.Width).shared)
    }

    @Test
    fun `a resize in a row still snaps to what stays where it is`() {
        val tall = shape("b", FrameSpec(w = 80.0, h = 160.0))
        val measured = mapOf(
            "row" to Rect(200f, 100f, 1200f, 700f),
            "a" to Rect(200f, 100f, 300f, 200f),
            "b" to Rect(320f, 100f, 400f, 260f),
        )
        // The height of "a" moves nothing in a row with a height of its own: its bottom edge meets the centre of "b".
        assertEquals(80.0, resizedInRow(row(fixed, a, tall), measured, "S", 0f, -22f).h)
    }

    @Test
    fun `a resize of a centred child does not snap to a place that its edge does not reach`() {
        val row = row(fixed, a, shape("b", FrameSpec(w = 80.0, h = 160.0)), align = "center")
        val measured = mapOf(
            "row" to Rect(200f, 100f, 1200f, 700f),
            "a" to Rect(200f, 350f, 300f, 450f),
            "b" to Rect(320f, 320f, 400f, 480f),
        )
        // The pointer ends 2 units before the bottom of "b", but the row centres "a", so its edge goes only half as far.
        assertEquals(128.0, resizedInRow(row, measured, "S", 0f, 28f).h)
        // The height of "b" is still one to match.
        assertEquals(160.0, resizedInRow(row, measured, "S", 0f, 57f).h)
    }

    @Test
    fun `a resize snaps to the first child of a row that spreads its children`() {
        val row = row(fixed, shape("b", FrameSpec(w = 800.0, h = 100.0)), a, justify = "spaceBetween")
        val measured = mapOf(
            "row" to Rect(200f, 100f, 1200f, 700f),
            "b" to Rect(200f, 100f, 1000f, 200f),
            "a" to Rect(1100f, 100f, 1200f, 200f),
        )
        // The left edge ends 2 units before the right edge of "b", which stays at the start of the row.
        assertEquals(200.0, resizedInRow(row, measured, "W", -98f, 0f).w)
    }

    @Test
    fun `only the children that a resize pushes along the row move`() {
        fun moved(row: NodeSpec): Set<String> = controller(row).resizeReflow(setOf("a")).getValue(WeightedSide.Width).moved
        fun child(id: String, weight: Double? = null) = shape(id, FrameSpec(w = 80.0.takeIf { weight == null }, h = 100.0), weight = weight)

        val spread = arrayOf(child("first"), a, child("next"), child("last"))
        assertEquals(setOf("next"), moved(row(fixed, *spread, justify = "spaceBetween")))
        assertEquals(setOf("first", "next", "last"), moved(row(fixed, *spread, justify = "spaceEvenly")))
        assertEquals(setOf("next", "last"), moved(row(fixed, *spread)))

        val flexible = arrayOf(child("first"), a, child("flex", weight = 1.0), child("last"))
        assertEquals(setOf("flex"), moved(row(fixed, *flexible)))
        val flexibleBefore = arrayOf(child("first"), child("flex", weight = 1.0), child("next"), a)
        assertEquals(setOf("flex", "next"), moved(row(fixed, *flexibleBefore)))
    }

    @Test
    fun `only the tallest child of a row changes what is around it with its height`() {
        fun reflow(height: Double): ResizeReflow {
            val sized = shape("a", FrameSpec(w = 100.0, h = height))
            val row = row(hugging, sized, shape("b", FrameSpec(w = 80.0, h = 160.0)), align = "end")
            return controller(row).resizeReflow(setOf("a")).getValue(WeightedSide.Height)
        }
        // The row stays as tall as "b", so "b" stays too.
        assertEquals(emptySet(), reflow(100.0).run { moved + grown + shared })
        assertEquals(setOf("b"), reflow(200.0).moved)
        assertEquals(setOf("row"), reflow(200.0).grown)
        assertEquals(setOf("b"), reflow(160.0).moved, "as tall as the other one: the row grows with it")
    }

    @Test
    fun `an element that has faded in since it was placed is a target`() = runComposeUiTest {
        val c = controller(
            shape("a", FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)),
            shape("in", FrameSpec(x = 500.0, y = 400.0, w = 90.0, h = 100.0)),
            // The stage has not registered this one, so its opacity counts.
            shape("clear", FrameSpec(x = 700.0, y = 400.0, w = 90.0, h = 100.0), opacity = 0.0),
        )
        val registry = StageInspectionRegistry()
        registry.measure("a", Rect(100f, 100f, 300f, 200f))
        registry.measure("in", Rect(500f, 400f, 590f, 500f), alpha = 0f, liveAlpha = { 1f })
        mount(c, registry)
        drag(from = Offset(150f, 150f), dx = 398f)
        assertEquals(500.0, c.frame("a").x)

        runOnIdle { c.store.undo() }
        waitForIdle()
        drag(from = Offset(150f, 150f), dx = 597f)
        assertEquals(697.0, c.frame("a").x)
    }
}
