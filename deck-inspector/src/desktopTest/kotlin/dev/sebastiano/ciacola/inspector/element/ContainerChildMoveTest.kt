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
import dev.sebastiano.ciacola.document.Build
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
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A drag or a nudge of an element inside a scaled, rotated or mirrored container moves what the
 * stage draws by the pointer's move or the nudge step, along the stage's axes. The frame is written
 * in the container's own space, so it moves by that delta taken back through the container.
 */
@OptIn(ExperimentalTestApi::class)
class ContainerChildMoveTest {

    private fun shape(id: String, frame: FrameSpec, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds)

    private val childFrame = FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 40.0)
    private val child = shape("child", childFrame)

    private fun stack(id: String, vararg children: NodeSpec) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(children = children.toList()),
    )

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "container-moves",
            title = "Container moves",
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

    private fun DocumentElementInspectorController.drag(id: String, dx: Double, dy: Double): Boolean {
        beginMultiDrag(id)
        updateMultiDrag(dx, dy)
        return commitMultiDrag(dx, dy)
    }

    private fun assertMoved(before: Rect, after: Rect, dx: Float, dy: Float, what: String, tolerance: Float = 0.02f) {
        val expected = before.translate(dx, dy)
        val off = maxOf(abs(expected.left - after.left), abs(expected.top - after.top), abs(expected.right - after.right), abs(expected.bottom - after.bottom))
        assertTrue(off <= tolerance, "$what: expected $expected but was $after")
    }

    /** Each container transform the stage can draw a child through. */
    private val containers: Map<String, NodeSpec> = mapOf(
        "scale 2" to stack("box", child).copy(scale = ScaleValue.Uniform(2.0)),
        "scale 0.5 about the centre" to stack("box", child).copy(scale = ScaleValue.Uniform(0.5), origin = null),
        "scale x 2, y 0.5" to stack("box", child).copy(scale = ScaleValue.NonUniform(2.0, 0.5)),
        "rotation 90" to stack("box", child).copy(rotation = 90.0),
        "rotation 30" to stack("box", child).copy(rotation = 30.0),
        "mirrored" to stack("box", child).copy(scale = ScaleValue.NonUniform(-1.0, 1.0)),
        "nested" to stack("outer", stack("box", child).copy(rotation = 30.0, scale = ScaleValue.Uniform(0.5))).copy(scale = ScaleValue.Uniform(2.0), rotation = 90.0),
        "sheared by nesting" to stack("outer", stack("box", child).copy(rotation = 30.0)).copy(scale = ScaleValue.NonUniform(2.0, 1.0)),
    )

    @Test
    fun aDragInAContainerAtScaleTwoMovesTheFrameByHalfInOneUndoStep() {
        val c = controller(containers.getValue("scale 2"))
        c.selectNode("child")
        assertTrue(c.drag("child", 100.0, 0.0))
        assertEquals(childFrame.copy(x = 150.0), c.node("child").frame)
        c.store.undo()
        assertEquals(childFrame, c.node("child").frame)
        assertFalse(c.store.canUndo, "one drag is one undo step")
    }

    @Test
    fun aDraggedChildLandsWhereThePointerLeftIt() {
        for ((what, container) in containers) {
            val c = controller(container)
            c.selectNode("child")
            val before = c.drawn("child")
            assertTrue(c.drag("child", 100.0, 40.0), what)
            assertMoved(before, c.drawn("child"), 100f, 40f, what)
        }
    }

    @Test
    fun aSingleNodeDropLandsWhereThePointerLeftIt() {
        val c = controller(containers.getValue("rotation 90"))
        c.selectNode("child")
        val before = c.drawn("child")
        assertTrue(c.commitStageDrag("child", 100.0, 40.0))
        assertMoved(before, c.drawn("child"), 100f, 40f, "rotation 90")
    }

    @Test
    fun nudgesMoveAlongTheStageAxesByTheStepSeenOnTheStage() {
        val scaledFour = "scale 4" to stack("box", child).copy(scale = ScaleValue.Uniform(4.0))
        for ((what, container) in containers + scaledFour) {
            val c = controller(container)
            c.selectNode("child")
            val before = c.drawn("child")
            assertTrue(c.nudgeSelectedNodes(-1.0, 0.0), what)
            assertMoved(before, c.drawn("child"), -1f, 0f, "$what, one step left")
            repeat(9) { c.nudgeSelectedNodes(-1.0, 0.0) }
            assertMoved(before, c.drawn("child"), -10f, 0f, "$what, ten steps left", tolerance = 0.05f)
            repeat(5) { c.nudgeSelectedNodes(0.0, 10.0) }
            assertMoved(before, c.drawn("child"), -10f, 50f, "$what, then five long steps down", tolerance = 0.05f)
        }
    }

    @Test
    fun aMixedSelectionMovesTogetherOnTheStage() {
        val c = controller(
            shape("plain", FrameSpec(x = 1000.0, y = 700.0, w = 100.0, h = 50.0)),
            stack("scaled", shape("inScaled", childFrame)).copy(scale = ScaleValue.Uniform(2.0)),
            stack("turned", shape("inTurned", childFrame)).copy(rotation = 30.0),
            stack("whole", shape("inWhole", childFrame)).copy(scale = ScaleValue.Uniform(3.0)),
        )
        val start = c.store.document
        // `inWhole` is selected with its container: it moves along with it, and only once.
        val ids = linkedSetOf("plain", "inScaled", "inTurned", "whole", "inWhole")
        c.selectNodes(ids, primaryId = "plain")
        val before = ids.associateWith { c.drawn(it) }
        assertTrue(c.drag("plain", 60.0, -20.0))
        for (id in ids) assertMoved(before.getValue(id), c.drawn(id), 60f, -20f, id)
        assertEquals(FrameSpec(x = 1060.0, y = 680.0, w = 100.0, h = 50.0), c.node("plain").frame, "exact outside containers")
        assertEquals(childFrame, c.node("inWhole").frame, "its container carries it")
        c.store.undo()
        assertEquals(start, c.store.document, "one undo step")
    }

    @Test
    fun anElementOutsideTransformedContainersStillSnapsToHalfUnits() {
        val c = controller(stack("box", child), shape("plain", childFrame))
        for (id in listOf("child", "plain")) {
            c.selectNode(id)
            assertTrue(c.drag(id, 10.3, -5.7))
            assertEquals(childFrame.copy(x = 110.5, y = 44.5), c.node(id).frame, id)
        }
    }

    @Test
    fun alignKeepsWorkingOnLayoutBoxesInAScaledContainer() {
        val other = shape("other", FrameSpec(x = 220.0, y = 120.0, w = 60.0, h = 40.0))
        val c = controller(stack("box", child, other).copy(scale = ScaleValue.Uniform(2.0)))
        c.selectNodes(linkedSetOf("child", "other"), primaryId = "child")
        assertTrue(c.alignSelectedNodes(NodeAlignment.Left))
        assertEquals(100.0, c.node("child").frame?.x)
        assertEquals(100.0, c.node("other").frame?.x)
    }

    @Test
    fun aContainerScaledToZeroTakesNoMove() {
        for (scale in listOf(ScaleValue.Uniform(0.0), ScaleValue.NonUniform(1.0, 0.0))) {
            val c = controller(stack("box", child).copy(scale = scale))
            c.selectNode("child")
            assertFalse(c.nudgeSelectedNodes(10.0, 10.0))
            assertFalse(c.drag("child", 100.0, 40.0))
            assertEquals(childFrame, c.node("child").frame)
            assertFalse(c.store.canUndo)
        }
    }

    @Test
    fun allBuildsAppliesTheMoveOfTheEditedBuildToEveryBuild() {
        // The container draws at scale 2 on the first build and at scale 4 on the second.
        val zoom = Build.Change(beat = 1, set = buildJsonObject { put("scale", 4.0) })
        val slide = Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("x", 300.0) }) })
        val container = stack("box", shape("child", childFrame, builds = listOf(slide))).copy(scale = ScaleValue.Uniform(2.0), builds = listOf(zoom))
        val c = controller(container, beat = 1)
        c.selectNode("child")
        c.editAllBuilds = true
        val before = c.drawn("child")
        assertTrue(c.drag("child", 100.0, 0.0))
        assertMoved(before, c.drawn("child"), 100f, 0f, "the build being edited follows the pointer")
        assertEquals(125.0, c.node("child").frame?.x, "the first build moves by the same 25 units of the container")
        assertEquals(325.0, JsonMergePatch.resolveNodeAtBeat(c.node("child"), 1).frame?.x)
    }

    @Test
    fun aChildTheContainerAlignsIsPinnedWhereItWasThenMoved() {
        // No frame.x or frame.y: the stack places it, and the stage measures it through the stack's 2x.
        val aligned = shape("child", FrameSpec(w = 100.0, h = 40.0))
        val c = controller(stack("box", aligned).copy(scale = ScaleValue.Uniform(2.0)))
        // Laid out at (100, 50) in the stack, so it draws at (400, 200), 200 x 80.
        c.stageBoundsProvider = { id -> if (id == "child") Rect(400f, 200f, 600f, 280f) else null }
        c.selectNode("child")
        assertTrue(c.nudgeSelectedNodes(10.0, 0.0))
        assertEquals(childFrame.copy(x = 105.0), c.node("child").frame)
        assertEquals(Rect(410f, 200f, 610f, 280f), c.drawn("child"))
    }

    private fun ComposeUiTest.mount(c: DocumentElementInspectorController): StageDragPreview {
        val preview = StageDragPreview()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageDragPreview provides preview) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
        return preview
    }

    private fun assertPreview(preview: StageDragPreview, id: String, x: Float, y: Float) {
        val offset = preview.offsetFor(id)
        assertEquals(x, offset.x.value, 0.01f, "$id: preview x")
        assertEquals(y, offset.y.value, 0.01f, "$id: preview y")
    }

    @Test
    fun theDragPreviewMovesEachElementInItsContainersSpace() = runComposeUiTest {
        val c = controller(
            shape("plain", FrameSpec(x = 1000.0, y = 700.0, w = 100.0, h = 50.0)),
            stack("scaled", shape("inScaled", childFrame)).copy(scale = ScaleValue.Uniform(2.0)),
            stack("turned", shape("inTurned", childFrame)).copy(rotation = 90.0),
        )
        c.selectNodes(linkedSetOf("plain", "inScaled", "inTurned"), primaryId = "plain")
        val preview = mount(c)
        runOnIdle {
            c.beginMultiDrag("plain")
            c.updateMultiDrag(100.0, 40.0)
        }
        waitForIdle()
        // The stage is drawn at half size, so 100 stage units are 50 dp.
        assertPreview(preview, "plain", 50f, 20f)
        assertPreview(preview, "inScaled", 25f, 10f)
        // A quarter turn clockwise: right on the stage is up in the container, and down is right.
        assertPreview(preview, "inTurned", 20f, -50f)
        // The outline and the X and Y readout read the layout box, which moves with the frame.
        runOnIdle {
            val move = c.layoutMoveOf("inTurned", Offset(100f, 40f))
            assertEquals(40f, move.x, 0.01f)
            assertEquals(-100f, move.y, 0.01f)
            assertEquals(Offset(100f, 40f), c.layoutMoveOf("plain", Offset(100f, 40f)))
        }
    }

    @Test
    fun aPointerDragPreviewsAndDropsTheChildUnderThePointer() = runComposeUiTest {
        val c = controller(containers.getValue("scale 2"))
        val start = c.store.document
        val before = c.drawn("child") // (400, 200)-(600, 280) on the stage, so (200, 100)-(300, 140) dp.
        val preview = mount(c)
        val px = density.density
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")

        // Esc while the button is down puts everything back, and the rest of the drag does nothing.
        overlay.performMouseInput {
            moveTo(Offset(250f * px, 120f * px))
            press()
            repeat(5) { moveBy(Offset(10f * px, 6f * px)) }
        }
        waitForIdle()
        assertEquals(setOf("child"), c.dragPreviewNodeIds)
        runOnIdle { assertTrue(c.cancelInnermost()) }
        overlay.performMouseInput {
            moveBy(Offset(10f * px, 6f * px))
            release()
        }
        waitForIdle()
        assertPreview(preview, "child", 0f, 0f)
        assertEquals(start, c.store.document)
        assertFalse(c.store.canUndo)

        // A drag back to where it started writes nothing.
        overlay.performMouseInput {
            moveTo(Offset(250f * px, 120f * px))
            press()
            repeat(5) { moveBy(Offset(10f * px, 6f * px)) }
            repeat(5) { moveBy(Offset(-10f * px, -6f * px)) }
            release()
        }
        waitForIdle()
        assertEquals(start, c.store.document)
        assertFalse(c.store.canUndo)

        // Smart guides may pull the drag a little, so the pointer's move is read from the controller.
        overlay.performMouseInput {
            moveTo(Offset(250f * px, 120f * px))
            press()
            repeat(10) { moveBy(Offset(10f * px, 6f * px)) }
        }
        waitForIdle()
        val dx = c.dragPreviewDeltaX.toFloat()
        val dy = c.dragPreviewDeltaY.toFloat()
        assertTrue(dx > 150f && dy > 80f, "the drag moved ($dx, $dy)")
        // The container doubles the preview: half of the move, at half the stage's size.
        assertPreview(preview, "child", dx / 4f, dy / 4f)
        overlay.performMouseInput { release() }
        waitForIdle()
        assertMoved(before, c.drawn("child"), dx, dy, "after the drop")
        runOnIdle { c.store.undo() }
        assertEquals(start, c.store.document, "one undo step")
    }
}
