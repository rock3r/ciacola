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
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A resize or a turn of an element inside a scaled, rotated or mirrored container follows the
 * pointer on the stage, and the sides that are not dragged stay where they are.
 */
@OptIn(ExperimentalTestApi::class)
class ContainerChildResizeTest {

    private fun shape(id: String, frame: FrameSpec) = NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun stack(id: String, vararg children: NodeSpec) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(children = children.toList()),
    )

    /** An element without a position: its container places it. */
    private val aligned = shape("child", FrameSpec(w = 100.0, h = 40.0))

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "container-resizes",
            title = "Container resizes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", beat)
        }
    }

    private fun DocumentElementInspectorController.node(id: String): NodeSpec =
        assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id))

    private fun DocumentElementInspectorController.drawn(id: String): Rect =
        assertNotNull(DocumentElementArrangeOps.nodeDrawnStageBounds(this, id))

    private fun assertRect(expected: Rect, actual: Rect, what: String, tolerance: Float = 0.1f) {
        val off = maxOf(abs(expected.left - actual.left), abs(expected.top - actual.top), abs(expected.right - actual.right), abs(expected.bottom - actual.bottom))
        assertTrue(off <= tolerance, "$what: expected $expected but was $actual")
    }

    private fun assertFrame(x: Double?, y: Double?, w: Double, h: Double, actual: FrameSpec?) {
        fun near(expected: Double?, value: Double?) = if (expected == null || value == null) expected == value else abs(expected - value) <= 0.05
        val same = near(x, actual?.x) && near(y, actual?.y) && near(w, actual?.w) && near(h, actual?.h)
        assertTrue(same, "expected ($x, $y, $w, $h) but was $actual")
    }

    /** Mounts the stage at half a dp per stage unit. [measured] is where the renderer says each node is. */
    private fun ComposeUiTest.mount(c: DocumentElementInspectorController, measured: Map<String, Rect> = emptyMap()) {
        val registry = StageInspectionRegistry()
        for ((id, bounds) in measured) {
            registry.record(StageNodeSnapshot(elementId = id, kind = "Shape", label = id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds))
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun handleTag(id: String, handle: String) = "ciacola-stage-resize-handle-$id-$handle"

    /** Presses [handle] and drags it by ([dx], [dy]) stage units. The button stays down. */
    private fun ComposeUiTest.pull(id: String, handle: String, dx: Float, dy: Float) {
        val step = Offset(dx, dy) * (density.density * 0.5f / 10f)
        onNodeWithTag(handleTag(id, handle), useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.letGo() {
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
    }

    private fun ComposeUiTest.centerOf(tag: String): Offset =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center

    @Test
    fun aChildItsScaledContainerAlignsKeepsItsPlaceWhenResized() = runComposeUiTest {
        val c = controller(stack("box", aligned).copy(scale = ScaleValue.Uniform(2.0)))
        val start = c.store.document
        c.selectNode("child")
        // Laid out at (100, 50) in the stack, so it draws at (400, 200), 200 x 80.
        mount(c, mapOf("child" to Rect(400f, 200f, 600f, 280f)))
        pull("child", "E", 100f, 0f)
        letGo()
        assertFrame(100.0, 50.0, 150.0, 40.0, c.node("child").frame)
        assertRect(Rect(400f, 200f, 700f, 280f), c.drawn("child"), "only the dragged side moved")
        runOnIdle { c.store.undo() }
        assertEquals(start, c.store.document, "one undo step")
        assertFalse(c.store.canUndo)
    }

    @Test
    fun aChildItsRotatedContainerAlignsKeepsItsPlaceWhenResized() = runComposeUiTest {
        // Tall enough that its short side shows a middle handle.
        val child = shape("child", FrameSpec(w = 100.0, h = 80.0))
        val turned = stack("box", child).copy(rotation = 90.0, frame = FrameSpec(x = 600.0, y = 200.0, w = 400.0, h = 200.0))
        val c = controller(turned)
        c.selectNode("child")
        // (100, 50) in the stack is (550, 300) on the stage: a quarter turn about (600, 200).
        mount(c, mapOf("child" to Rect(470f, 300f, 550f, 400f)))
        // The child's own right side is at the bottom.
        pull("child", "E", 0f, 50f)
        letGo()
        assertFrame(100.0, 50.0, 150.0, 80.0, c.node("child").frame)
        assertRect(Rect(470f, 300f, 550f, 450f), c.drawn("child"), "only the dragged side moved")
    }

    @Test
    fun aChildOfAScaledRowFollowsTheHandle() = runComposeUiTest {
        val row = NodeSpec(
            id = "row",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
            origin = Vec2(0.0, 0.0),
            scale = ScaleValue.Uniform(2.0),
            row = ContainerPayload(children = listOf(aligned)),
        )
        val c = controller(row)
        c.selectNode("child")
        mount(c, mapOf("child" to Rect(440f, 100f, 640f, 180f)))
        val handle = centerOf(handleTag("child", "E"))
        pull("child", "E", 100f, 0f)
        val moved = centerOf(handleTag("child", "E")) - handle
        assertEquals(50f * density.density, moved.x, 1.5f, "the handle stays under the pointer")
        assertEquals(0f, moved.y, 1.5f)
        letGo()
        assertFrame(null, null, 150.0, 40.0, c.node("child").frame)
    }

    @Test
    fun resizingInAnEnlargedContainerDoesNotJumpInContainerHalfUnits() = runComposeUiTest {
        val c = controller(stack("box", shape("child", FrameSpec(x = 10.0, y = 5.0, w = 50.0, h = 20.0))).copy(scale = ScaleValue.Uniform(4.0)))
        c.selectNode("child")
        mount(c)
        assertRect(Rect(240f, 120f, 440f, 200f), c.drawn("child"), "before")
        pull("child", "W", 37f, 0f)
        letGo()
        assertRect(Rect(277f, 120f, 440f, 200f), c.drawn("child"), "after")
    }

    @Test
    fun aResizeInARotatedContainerKeepsTheOppositeCorner() = runComposeUiTest {
        val box = stack("box", shape("child", FrameSpec(x = 100.0, y = 50.0, w = 200.0, h = 100.0))).copy(rotation = 30.0, frame = FrameSpec(x = 600.0, y = 200.0, w = 400.0, h = 200.0))
        val c = controller(box)
        c.selectNode("child")
        mount(c)
        fun corner() = assertNotNull(DocumentElementArrangeOps.nodeDrawnStageQuad(c, "child")).pointAt(1f, 1f)
        val before = corner()
        pull("child", "NW", -41f, -13f)
        letGo()
        assertTrue(assertNotNull(c.node("child").frame?.w) > 210.0, "it was resized")
        assertTrue((corner() - before).getDistance() <= 0.05f, "the opposite corner moved from $before to ${corner()}")
    }

    @Test
    fun theLeastSizeInAnEnlargedContainerDoesNotPushTheOppositeSide() = runComposeUiTest {
        val c = controller(stack("box", shape("child", FrameSpec(x = 10.0, y = 5.0, w = 50.0, h = 20.0))).copy(scale = ScaleValue.Uniform(4.0)))
        c.selectNode("child")
        mount(c)
        pull("child", "W", 300f, 0f)
        letGo()
        assertRect(Rect(376f, 120f, 440f, 200f), c.drawn("child"), "at the least width, 16 units of the container")
    }

    @Test
    fun aResizeOfAnAlignedChildOnALaterBuildLeavesTheFirstBuildAlone() = runComposeUiTest {
        val c = controller(stack("box", aligned).copy(scale = ScaleValue.Uniform(2.0)), beat = 1)
        c.selectNode("child")
        c.editAllBuilds = false
        mount(c, mapOf("child" to Rect(400f, 200f, 600f, 280f)))
        pull("child", "E", 100f, 0f)
        letGo()
        assertEquals(aligned.frame, c.node("child").frame, "the first build")
        assertFrame(100.0, 50.0, 150.0, 40.0, JsonMergePatch.resolveNodeAtBeat(c.node("child"), 1).frame)
    }

    private fun DocumentElementInspectorController.turn(ids: Set<String>, degrees: Double, state: StageRotateState? = null) {
        fun at(angle: Double) = Offset((100.0 * cos(Math.toRadians(angle))).toFloat(), (100.0 * sin(Math.toRadians(angle))).toFloat())
        val drag = StageRotateDrag(this, state, Offset.Zero, at(0.0), resolvedRotations(ids))
        assertTrue(drag.begin())
        for (step in 1..6) drag.update(at(degrees * step / 6), snapToSteps = false)
        if (state == null) drag.end(commit = true)
    }

    @Test
    fun aTurnInAMirroredContainerFollowsThePointer() {
        val mirrored = stack("box", shape("child", FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 40.0))).copy(scale = ScaleValue.NonUniform(-1.0, 1.0))
        val c = controller(mirrored, shape("plain", FrameSpec(x = 900.0, y = 500.0, w = 100.0, h = 40.0)))
        c.turn(setOf("child", "plain"), 30.0)
        assertEquals(-30.0, c.node("child").rotation, "the mirror shows this as a clockwise turn")
        assertEquals(30.0, c.node("plain").rotation)
        c.store.undo()
        assertEquals(0.0, c.node("child").rotation)
        assertFalse(c.store.canUndo, "one undo step")

        val state = StageRotateState()
        c.turn(setOf("child", "plain"), 30.0, state)
        assertEquals("+30°", state.readout, "the readout of several elements is the turn on the stage")
    }

    @Test
    fun aSelectedContainerCarriesItsSelectedChildThroughATurn() = runComposeUiTest {
        val c = controller(stack("box", shape("child", FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 40.0))))
        c.selectNodes(linkedSetOf("box", "child"), primaryId = "box")
        mount(c)
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val pivot = centerOf("ciacola-doc-stage-multi-selection-bounds")
        val from = centerOf(handleTag(MULTI_SELECTION_HANDLE_KEY, "SE")) - pivot
        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        overlay.performMouseInput {
            moveTo(pivot + from)
            press()
            for (step in 1..12) {
                val a = Math.toRadians(90.0 * step / 12)
                moveTo(pivot + Offset((from.x * cos(a) - from.y * sin(a)).toFloat(), (from.x * sin(a) + from.y * cos(a)).toFloat()))
            }
            release()
        }
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()
        assertEquals(90.0, c.node("box").rotation, 1.0)
        assertEquals(0.0, c.node("child").rotation, "the container already turns it")
    }

    /** Resizes [ids] together in several steps, to [sx] by [sy] times their union, and checks where each one draws. */
    private fun DocumentElementInspectorController.assertGroupResize(what: String, ids: Set<String>, sx: Float, sy: Float) {
        selectNodes(LinkedHashSet(ids), primaryId = ids.first())
        val before = ids.associateWith { drawn(it) }
        val layouts = ids.associateWith { assertNotNull(DocumentElementArrangeOps.nodeChromeLayoutBounds(this, it)) }
        val union = assertNotNull(StageArrangeMath.unionBounds(before.values))
        fun scaled(r: Rect, kx: Float, ky: Float) = Rect(
            union.left + (r.left - union.left) * kx,
            union.top + (r.top - union.top) * ky,
            union.left + (r.right - union.left) * kx,
            union.top + (r.bottom - union.top) * ky,
        )
        assertTrue(beginGroupResizeGesture(ids.size), what)
        for (step in 1..4) {
            assertTrue(updateGroupResizeGesture(union, scaled(union, 1f + (sx - 1f) * step / 4, 1f + (sy - 1f) * step / 4), layouts), what)
        }
        endGroupResizeGesture(commit = true)
        for (id in ids) assertRect(scaled(before.getValue(id), sx, sy), drawn(id), "$what: $id")
        store.undo()
        assertFalse(store.canUndo, "$what: one undo step")
    }

    private val first = shape("first", FrameSpec(x = 20.0, y = 20.0, w = 60.0, h = 30.0))
    private val second = shape("second", FrameSpec(x = 120.0, y = 80.0, w = 100.0, h = 40.0))

    @Test
    fun resizingSeveralChildrenTogetherScalesWhatTheStageShows() {
        val box = stack("box", first, second)
        controller(box.copy(scale = ScaleValue.Uniform(2.0))).assertGroupResize("scale 2", setOf("first", "second"), 1.5f, 2f)
        controller(box.copy(scale = ScaleValue.NonUniform(-1.0, 1.0))).assertGroupResize("mirrored", setOf("first", "second"), 1.5f, 2f)
        controller(box.copy(rotation = 90.0)).assertGroupResize("rotation 90", setOf("first", "second"), 1.5f, 2f)
        controller(box.copy(rotation = 30.0)).assertGroupResize("rotation 30", setOf("first", "second"), 1.5f, 1.5f)
    }

    @Test
    fun aChildItsContainerAlignsScalesWithTheOthers() {
        val placedByStack = second.copy(frame = FrameSpec(w = 100.0, h = 40.0))
        val c = controller(stack("box", first, placedByStack).copy(scale = ScaleValue.Uniform(2.0)))
        // Laid out at (120, 80) in the stack.
        c.stageBoundsProvider = { id -> if (id == "second") Rect(440f, 260f, 640f, 340f) else null }
        c.assertGroupResize("aligned", setOf("first", "second"), 1.5f, 2f)
    }

    @Test
    fun aScaledContainerAndItsChildResizeTogether() {
        // Scaled about its centre, which moves as the container grows.
        val box = stack("box", first).copy(scale = ScaleValue.Uniform(2.0), origin = null)
        controller(box).assertGroupResize("container and child", setOf("box", "first"), 1.5f, 2f)
    }
}
