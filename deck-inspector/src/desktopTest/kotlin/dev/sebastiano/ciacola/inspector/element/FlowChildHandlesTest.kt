package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** A child of a row or a column has a resize handle only on an edge that the layout lets move. */
@OptIn(ExperimentalTestApi::class)
class FlowChildHandlesTest {

    private val all = StageResizeHandle.entries.map { it.name }.toSet()

    /** The handles for the given sides, and the corners between them. */
    private fun sides(vararg sides: String): Set<String> =
        all.filterTo(HashSet()) { handle -> handle.all { it.toString() in sides } }

    private fun shape(id: String, w: Double? = 100.0, h: Double? = 100.0, weight: Double? = null) =
        NodeSpec(id = id, frame = FrameSpec(w = w, h = h), weight = weight, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private val fixed = FrameSpec(x = 200.0, y = 100.0, w = 1000.0, h = 600.0)
    private val hugging = FrameSpec(x = 200.0, y = 100.0)

    private fun flow(justify: String? = null, align: String? = null, vararg children: NodeSpec) =
        ContainerPayload(children = children.toList().ifEmpty { listOf(shape("a")) }, justify = justify, alignItems = align)

    private fun row(payload: ContainerPayload, frame: FrameSpec = fixed) = NodeSpec(id = "row", frame = frame, row = payload)
    private fun column(payload: ContainerPayload, frame: FrameSpec = fixed) = NodeSpec(id = "column", frame = frame, column = payload)

    private fun controller(vararg nodes: NodeSpec, select: Set<String> = setOf("a")): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "handles", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNodes(select, primaryId = select.first())
        }
    }

    /** Mounts the stage at half a dp per stage unit. [measured] is where the renderer says each node is. */
    private fun ComposeUiTest.mount(c: DocumentElementInspectorController, measured: Map<String, Rect>) {
        val registry = StageInspectionRegistry()
        for ((id, bounds) in measured) {
            registry.record(StageNodeSnapshot(elementId = id, kind = "Shape", label = id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds))
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.handles(id: String = "a"): Set<String> = all.filterTo(HashSet()) {
        onAllNodesWithTag("ciacola-stage-resize-handle-$id-$it", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private val somewhere = Rect(500f, 300f, 600f, 400f)

    private fun assertHandles(expected: Set<String>, node: NodeSpec, what: String, measured: Map<String, Rect> = mapOf("a" to somewhere)) = runComposeUiTest {
        mount(controller(node), measured)
        assertEquals(expected, handles(), what)
    }

    @Test
    fun `a row keeps the handles of the edges that its alignment lets move`() {
        assertHandles(sides("E", "S"), row(flow()), "no alignment")
        assertHandles(sides("E", "S"), row(flow("start", "start")), "start")
        assertHandles(all, row(flow("center", "center")), "centre: both edges move")
        assertHandles(sides("W", "N"), row(flow("end", "end")), "end")
        assertHandles(sides("E", "N"), row(flow("start", "end")), "start and bottom")
        assertHandles(sides("E", "S"), row(flow("start", "stretch")), "stretch draws at the start")
    }

    @Test
    fun `a column keeps the handles of the edges that its alignment lets move`() {
        assertHandles(sides("E", "S"), column(flow("start", "start")), "start")
        assertHandles(all, column(flow("center", "center")), "centre")
        assertHandles(sides("W", "N"), column(flow("end", "end")), "end")
        assertHandles(sides("W", "S"), column(flow("start", "end")), "start and right")
    }

    @Test
    fun `the space modes hold the outer edges only`() {
        val a = shape("a")
        val b = shape("b")
        val c = shape("c")
        assertHandles(sides("E", "S"), row(flow("spaceBetween", null, a, b, c)), "first")
        assertHandles(sides("E", "W", "S"), row(flow("spaceBetween", null, b, a, c)), "middle")
        assertHandles(sides("W", "S"), row(flow("spaceBetween", null, b, c, a)), "last")
        assertHandles(sides("E", "S"), row(flow("spaceBetween", null, a)), "alone")
        assertHandles(sides("E", "W", "S"), row(flow("spaceAround", null, a, b, c)), "around")
        assertHandles(sides("E", "W", "S"), row(flow("spaceEvenly", null, a, b, c)), "evenly")
    }

    @Test
    fun `children with a weight give way on their side`() {
        val a = shape("a")
        val share = shape("b", w = null, weight = 1.0)
        assertHandles(sides("E", "S"), row(flow("end", null, a, share)), "the share is after it")
        assertHandles(sides("W", "S"), row(flow("start", null, share, a)), "the share is before it")
        assertHandles(sides("E", "W", "S"), row(flow("start", null, share, a, share.copy(id = "c"))), "on both sides")
    }

    @Test
    fun `a container without a size grows with its child`() {
        val small = shape("b", h = 40.0)
        val tall = shape("b", h = 300.0)
        assertHandles(sides("E", "S"), row(flow("end", "end"), hugging), "the only child")
        assertHandles(sides("E", "S"), row(flow("end", "end", shape("a"), small), hugging), "the largest child")
        assertHandles(sides("E", "N"), row(flow("end", "end", shape("a"), tall), hugging), "a smaller child")
        assertHandles(sides("E", "N", "S"), row(flow("end", "end", shape("a"), shape("b")), hugging), "as large as the other one")
    }

    @Test
    fun `a container inside another one passes its growth on`() {
        val inner = column(flow(), FrameSpec())
        assertHandles(sides("W", "N"), row(flow("end", "end", inner)), "at the end")
        assertHandles(all, row(flow("center", "center", inner)), "in the centre")
        assertHandles(sides("E", "S"), row(flow("end", "end", inner.copy(frame = FrameSpec(w = 400.0, h = 300.0)))), "with its own size")
        val stack = NodeSpec(id = "stack", frame = fixed, stack = ContainerPayload(children = listOf(inner.copy(align = "bottomEnd"))))
        assertHandles(sides("W", "N"), stack, "aligned in a stack")
    }

    @Test
    fun `a child larger than its container is centred on it`() {
        val a = shape("a", w = 1200.0, h = 700.0)
        val measured = mapOf("a" to Rect(100f, 50f, 1300f, 750f))
        assertHandles(all, row(flow("start", "start", a)), "too large", measured)
        val padded = flow("start", "start", shape("a", w = 950.0, h = 590.0)).copy(padding = PaddingSpec(50.0))
        assertHandles(all, row(padded), "too large inside the padding", measured)
        assertHandles(sides("E", "S"), row(padded.copy(padding = null)), "it fits", measured)
        assertHandles(sides("E", "S"), row(flow("end", null, shape("a"), shape("b", w = 1200.0))), "the next one takes the rest", measured)
    }

    @Test
    fun `a turned or mirrored container is read along its own sides`() {
        val start = row(flow("start", "start"))
        // The handles of a turned child are named after its own sides, so they turn with it.
        assertHandles(sides("E", "S"), start.copy(rotation = 30.0), "30 degrees", mapOf("a" to Rect(500f, 300f, 636.6f, 436.6f)))
        assertHandles(sides("E", "S"), start.copy(rotation = 90.0), "a quarter turn")
        assertHandles(sides("E", "S"), start.copy(rotation = 180.0), "a half turn")
        assertHandles(sides("E", "S"), start.copy(scale = ScaleValue.Uniform(2.0)), "twice as large", mapOf("a" to Rect(500f, 300f, 700f, 500f)))
        // A mirrored child keeps a level frame, where E is the right side on the stage.
        assertHandles(sides("W", "S"), start.copy(scale = ScaleValue.NonUniform(-1.0, 1.0)), "mirrored left to right")
        assertHandles(sides("E", "N"), start.copy(scale = ScaleValue.NonUniform(1.0, -1.0)), "mirrored top to bottom")
    }

    @Test
    fun `a child with its own turn or scale moves about its centre`() {
        val a = shape("a")
        assertHandles(all, row(flow("start", "start", a.copy(rotation = 90.0))), "a quarter turn")
        // Its own right side is on the left of the stage, where the row holds it.
        assertHandles(sides("W", "N"), row(flow("start", "start", a.copy(rotation = 180.0))), "a half turn")
        assertHandles(all, row(flow("start", "start", a.copy(scale = ScaleValue.Uniform(2.0)))), "twice as large")
    }

    @Test
    fun `elements that no row or column places keep every handle`() {
        val free = shape("a").copy(frame = FrameSpec(x = 500.0, y = 300.0, w = 100.0, h = 100.0))
        assertHandles(all, free, "on the slide")
        fun stack(child: NodeSpec) = NodeSpec(id = "stack", frame = fixed, stack = ContainerPayload(children = listOf(child)))
        assertHandles(all, stack(free), "at a position in a stack")
        assertHandles(all, stack(shape("a").copy(align = "bottomEnd")), "aligned in a stack")
        assertHandles(all, row(flow("start", "start", stack(free).copy(frame = FrameSpec(w = 800.0, h = 500.0)))), "in a stack in a row")
    }

    @Test
    fun `several selected elements keep every handle`() = runComposeUiTest {
        val c = controller(row(flow("start", "start", shape("a"), shape("b"))), select = setOf("a", "b"))
        mount(c, mapOf("a" to Rect(200f, 100f, 300f, 200f), "b" to Rect(300f, 100f, 400f, 200f)))
        assertEquals(all, handles(MULTI_SELECTION_HANDLE_KEY))
    }

    /** At the bottom of a row that hugs its children, the smaller child grows up, and past the tallest one it grows down. */
    @Test
    fun `a drag keeps its handle when another edge starts to move`() = runComposeUiTest {
        val c = controller(row(flow("start", "end", shape("a"), shape("b", h = 160.0)), hugging))
        mount(c, mapOf("a" to Rect(200f, 160f, 300f, 260f)))
        assertEquals(sides("E", "N"), handles())
        val step = Offset(0f, -100f) * (density.density * 0.5f / 10f)
        onNodeWithTag("ciacola-stage-resize-handle-a-N", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
        }
        repeat(10) {
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { moveBy(step) }
            waitForIdle()
        }
        assertEquals(sides("E", "N"), handles(), "during the drag")
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
        assertEquals(FrameSpec(w = 100.0, h = 200.0), DocumentThemeResolver.findNode(c.store.document.slides.single().nodes, "a")?.frame)
        assertEquals(sides("E", "S"), handles(), "after the drag")
    }
}
