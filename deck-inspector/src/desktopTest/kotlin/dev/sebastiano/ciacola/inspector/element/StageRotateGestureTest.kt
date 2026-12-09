package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `⌘`-dragging (`Ctrl` elsewhere) a selection handle rotates the selection about its centre as ONE
 * "Edit rotation" undo step, shows the angle while dragging, and leaves the frame alone.
 */
@OptIn(ExperimentalTestApi::class)
class StageRotateGestureTest {

    private fun shape(id: String, x: Double, y: Double, rotation: Double = 0.0, h: Double = 200.0) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = 400.0, h = h),
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
    )

    private fun doc(vararg nodes: NodeSpec) = DeckDocument(
        id = "rotate-drag",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s1", nodes = nodes.toList())),
    )

    private fun ComposeUiTest.mount(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
    }

    /** Overlay position of [tag]'s centre. */
    private fun ComposeUiTest.centerOf(tag: String): Offset {
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit").fetchSemanticsNode().boundsInRoot
        return onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center - overlay.topLeft
    }

    /** [from] turned [degrees] clockwise about [pivot], in [steps] arcs so the drag follows the circle. */
    private fun arc(pivot: Offset, from: Offset, degrees: Double, steps: Int = 12): List<Offset> {
        val v = from - pivot
        return (1..steps).map { i ->
            val a = Math.toRadians(degrees * i / steps)
            pivot + Offset((v.x * cos(a) - v.y * sin(a)).toFloat(), (v.x * sin(a) + v.y * cos(a)).toFloat())
        }
    }

    private fun rotationOf(store: DeckDocumentStore, id: String) = store.document.slides.single().nodes.single { it.id == id }.rotation

    @Test
    fun `a primary modifier drag on a handle rotates the node as one undo step`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(shape("box", 400.0, 200.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        mount(c)
        val px = density.density
        // Frame centre (600, 300) stage units, drawn at half a dp per unit.
        val pivot = Offset(300f * px, 150f * px)
        val start = centerOf("ciacola-stage-resize-handle-box-SE")
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val undoBefore = store.undoHistoryLabels()

        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        overlay.performMouseInput {
            moveTo(start)
            press()
            arc(pivot, start, 90.0).forEach { moveTo(it) }
        }
        waitForIdle()
        // The angle shows on the stage while the button is down.
        onNodeWithTag("ciacola-stage-dimension-pill", useUnmergedTree = true).assertExists()
        onNodeWithText("90°", useUnmergedTree = true).assertExists()
        overlay.performMouseInput { release() }
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()

        assertEquals(90.0, rotationOf(store, "box"), "the node turned a quarter turn clockwise")
        assertEquals(FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0), store.document.slides.single().nodes.single().frame, "the frame stays")
        onNodeWithTag("ciacola-stage-dimension-pill", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(undoBefore + "Edit rotation", store.undoHistoryLabels(), "the whole drag is one undo step")
        runOnIdle { store.undo() }
        assertEquals(0.0, rotationOf(store, "box"), "undo turns it back")
    }

    @Test
    fun `a thin node keeps its side handle through a turn, on its own turned edge`() = runComposeUiTest {
        // A 400x30 shape shows its N handle. At 90 degrees its axis-aligned bounds are too narrow for
        // one, but the turned frame keeps the node's own 400-unit top edge, as in Keynote.
        val store = DeckDocumentStore(doc(shape("thin", 400.0, 300.0, h = 30.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("thin")
        }
        mount(c)
        val px = density.density
        // Frame centre (600, 315) stage units, drawn at half a dp per unit.
        val pivot = Offset(300f * px, 157.5f * px)
        val start = centerOf("ciacola-stage-resize-handle-thin-N")
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")

        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        overlay.performMouseInput {
            moveTo(start)
            press()
        }
        // Let the overlay recompose after every step, as it does between real pointer events.
        arc(pivot, start, 90.0).forEach { point ->
            overlay.performMouseInput { moveTo(point) }
            waitForIdle()
        }
        // The handle is close to the centre, so pixel rounding moves the angle by a degree or two.
        val turned = rotationOf(store, "thin")
        assertTrue(turned in 85.0..95.0, "the drag is still running near a quarter turn, got $turned")
        onNodeWithTag("ciacola-stage-resize-handle-thin-N", useUnmergedTree = true).assertExists() // still held
        overlay.performMouseInput { release() }
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()

        assertEquals(turned, rotationOf(store, "thin"), "the turn is kept after release")
        // A quarter turn clockwise moves the top edge to the right of the centre.
        val n = centerOf("ciacola-stage-resize-handle-thin-N")
        assertTrue(n.x > pivot.x + 10f * px && kotlin.math.abs(n.y - pivot.y) < 30f * px, "the N handle sits on the turned top edge: $n, centre $pivot")
    }

    @Test
    fun `shift snaps the drag to 45 degree steps`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(shape("box", 400.0, 200.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        mount(c)
        val px = density.density
        val pivot = Offset(300f * px, 150f * px)
        val start = centerOf("ciacola-stage-resize-handle-box-SE")
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")

        overlay.performKeyInput {
            keyDown(PrimaryModifierKey)
            keyDown(Key.ShiftLeft)
        }
        overlay.performMouseInput {
            moveTo(start)
            press()
            arc(pivot, start, 37.0, steps = 6).forEach { moveTo(it) }
            release()
        }
        overlay.performKeyInput {
            keyUp(Key.ShiftLeft)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        assertEquals(45.0, rotationOf(store, "box"), "37° snaps to 45°, as in Keynote")
    }

    @Test
    fun `holding the primary modifier over a handle shows the rotate cursor`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(shape("box", 400.0, 200.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        mount(c)
        val tag = "ciacola-stage-resize-handle-box-SE"
        fun cursorIs(kind: String) = onNodeWithTag(tag, useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(StageHandleCursorKey, kind))
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val start = centerOf(tag)

        overlay.performMouseInput { moveTo(start) }
        waitForIdle()
        cursorIs(STAGE_HANDLE_CURSOR_RESIZE)
        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        overlay.performMouseInput { moveTo(start + Offset(1f, 0f)) }
        waitForIdle()
        cursorIs(STAGE_HANDLE_CURSOR_ROTATE)
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        overlay.performMouseInput { moveTo(start) }
        waitForIdle()
        cursorIs(STAGE_HANDLE_CURSOR_RESIZE)
        assertEquals(0.0, rotationOf(store, "box"), "hovering changes nothing")
    }

    /** [p] turned [degrees] clockwise about [pivot]. */
    private fun turn(p: Offset, pivot: Offset, degrees: Double): Offset {
        val a = Math.toRadians(degrees)
        val v = p - pivot
        return pivot + Offset((v.x * cos(a) - v.y * sin(a)).toFloat(), (v.x * sin(a) + v.y * cos(a)).toFloat())
    }

    @Test
    fun `a turned node's handles sit on its turned corners`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(shape("box", 400.0, 200.0, rotation = 30.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        mount(c)
        val px = density.density
        // Half a dp per stage unit; the frame turns about its centre (600, 300).
        val s = 0.5f * px
        val center = Offset(600f, 300f)
        val axisX = turn(Offset(1f, 0f), Offset.Zero, 30.0)
        val axisY = turn(Offset(0f, 1f), Offset.Zero, 30.0)
        val push = 8f * px // 4 dp outset + half of an 8 dp handle
        val expected = mapOf(
            "NW" to (turn(Offset(400f, 200f), center, 30.0) * s - axisX * push - axisY * push),
            "NE" to (turn(Offset(800f, 200f), center, 30.0) * s + axisX * push - axisY * push),
            "SE" to (turn(Offset(800f, 400f), center, 30.0) * s + axisX * push + axisY * push),
            "SW" to (turn(Offset(400f, 400f), center, 30.0) * s - axisX * push + axisY * push),
            "E" to (turn(Offset(800f, 300f), center, 30.0) * s + axisX * push),
        )
        for ((name, at) in expected) {
            val actual = centerOf("ciacola-stage-resize-handle-box-$name")
            assertTrue((actual - at).getDistance() <= 1.5f, "$name handle sits on the turned frame: expected $at, got $actual")
        }
    }

    @Test
    fun `resizing a 30 degree turned node keeps the opposite corner fixed`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(shape("box", 400.0, 200.0, rotation = 30.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        mount(c)
        val px = density.density
        val s = 0.5f * px
        val undoBefore = store.undoHistoryLabels()
        fun nwCorner(): Offset {
            val f = store.document.slides.single().nodes.single().frame!!
            val center = Offset((f.x!! + f.w!! / 2).toFloat(), (f.y!! + f.h!! / 2).toFloat())
            return turn(Offset(f.x!!.toFloat(), f.y!!.toFloat()), center, 30.0)
        }
        val nwBefore = nwCorner()
        // 60 units along the node's own x axis and 40 along its y axis.
        val delta = turn(Offset(60f * s, 40f * s), Offset.Zero, 30.0)
        onNodeWithTag("ciacola-stage-resize-handle-box-SE", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(6) { moveBy(delta / 6f) }
            release()
        }
        waitForIdle()
        val frame = store.document.slides.single().nodes.single().frame!!
        assertEquals(460.0, frame.w!!, 1.0, "the width grows along the node's own x axis")
        assertEquals(240.0, frame.h!!, 1.0, "the height grows along the node's own y axis")
        val nwAfter = nwCorner()
        assertTrue((nwAfter - nwBefore).getDistance() <= 0.75f, "the NW corner stays where it was: $nwBefore -> $nwAfter")
        assertEquals(30.0, rotationOf(store, "box"), "the turn stays")
        assertEquals(1, store.undoHistoryLabels().size - undoBefore.size, "the drag is one undo step")
    }

    @Test
    fun `a drag without the modifier still resizes`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(shape("box", 400.0, 200.0)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        mount(c)
        val px = density.density
        onNodeWithTag("ciacola-stage-resize-handle-box-E", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(5) { moveBy(Offset(10f * px, 0f)) }
            release()
        }
        waitForIdle()
        assertEquals(0.0, rotationOf(store, "box"))
        assertEquals(500.0, store.document.slides.single().nodes.single().frame?.w, "the E handle resized the frame")
    }

    @Test
    fun `a multi selection turns every node about its own centre by the same angle`() = runComposeUiTest {
        val store = DeckDocumentStore(
            doc(shape("a", 100.0, 100.0), shape("b", 700.0, 500.0, rotation = 10.0)),
            initialLoad = DeckLoadState.Loaded,
        )
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNodes(setOf("a", "b"))
        }
        mount(c)
        val handle = "ciacola-stage-resize-handle-$MULTI_SELECTION_HANDLE_KEY-NE"
        val union = onNodeWithTag("ciacola-doc-stage-multi-selection-bounds", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val overlayTopLeft = onNodeWithTag("ciacola-doc-stage-direct-edit").fetchSemanticsNode().boundsInRoot.topLeft
        val pivot = union.center - overlayTopLeft
        val start = centerOf(handle)
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val framesBefore = store.document.slides.single().nodes.map { it.frame }

        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        overlay.performMouseInput {
            moveTo(start)
            press()
            arc(pivot, start, -45.0, steps = 9).forEach { moveTo(it) }
            release()
        }
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()

        assertEquals(-45.0, rotationOf(store, "a"), 0.5)
        assertEquals(-35.0, rotationOf(store, "b"), 0.5, "b keeps its 10° offset from a")
        assertEquals(framesBefore, store.document.slides.single().nodes.map { it.frame }, "no frame moves")
        runOnIdle { store.undo() }
        assertEquals(0.0, rotationOf(store, "a"))
        assertEquals(10.0, rotationOf(store, "b"), "one undo step turns both back")
    }
}
