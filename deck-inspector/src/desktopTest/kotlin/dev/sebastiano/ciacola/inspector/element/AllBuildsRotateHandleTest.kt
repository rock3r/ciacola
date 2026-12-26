package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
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
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PathAlignment
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The rotate handle of the stage, on a later build with All builds: every build turns by the same
 * amount, so an animation of the rotation stays.
 */
@OptIn(ExperimentalTestApi::class)
class AllBuildsRotateHandleTest {

    private fun change(set: String, beat: Int = 1, path: String? = null, alignOffset: Double? = null) =
        Build.Change(beat = beat, set = Json.parseToJsonElement(set).jsonObject, path = path, alignToPath = path != null, alignOffset = alignOffset)

    private fun box(rotation: Double, vararg builds: Build, id: String = "box") = NodeSpec(
        id = id,
        frame = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0),
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
        builds = builds.toList(),
    )

    private fun controller(vararg nodes: NodeSpec, beat: Int = 1, allBuilds: Boolean = true): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "rotate-all-builds",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", beat)
            selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
            editAllBuilds = allBuilds
        }
    }

    private fun DocumentElementInspectorController.node(id: String = "box"): NodeSpec =
        assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id))

    /** The rotation of [id] on each of the three builds. */
    private fun DocumentElementInspectorController.rotations(id: String = "box"): List<Double> =
        (0..2).map { JsonMergePatch.resolveNodeAtBeat(node(id), it).rotation }

    /** A pointer place at [degrees] around the pivot, which is [Offset.Zero]. */
    private fun at(degrees: Double) =
        Offset((100.0 * cos(Math.toRadians(degrees))).toFloat(), (100.0 * sin(Math.toRadians(degrees))).toFloat())

    private fun DocumentElementInspectorController.startTurn(vararg ids: String, state: StageRotateState? = null): StageRotateDrag {
        val drag = StageRotateDrag(this, state, Offset.Zero, at(0.0), resolvedRotations(ids.toList()))
        assertTrue(drag.begin())
        return drag
    }

    private fun DocumentElementInspectorController.turn(vararg ids: String, degrees: Double, shift: Boolean = false) {
        val drag = startTurn(*ids)
        for (step in 1..6) drag.update(at(degrees * step / 6), snapToSteps = shift)
        drag.end(commit = true)
    }

    private fun assertOneUndoStepBackTo(before: DeckDocument, c: DocumentElementInspectorController) {
        assertEquals(listOf(ROTATE_UNDO_LABEL), c.store.undoHistoryLabels())
        c.store.undo()
        assertEquals(before, c.store.document)
    }

    @Test
    fun `every build turns by the same amount`() {
        val c = controller(box(10.0, change("""{"rotation":90}"""), change("""{"rotation":-20}""", beat = 2)))
        val before = c.store.document
        c.turn("box", degrees = 30.0)
        assertEquals(listOf(40.0, 120.0, 10.0), c.rotations())
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `a build that does not set the rotation gets none of its own`() {
        val fade = change("""{"opacity":0.5}""", beat = 2)
        val c = controller(box(10.0, change("""{"rotation":90}"""), fade))
        c.turn("box", degrees = 30.0)
        assertEquals(fade, c.node().builds[1])
        assertEquals(listOf(40.0, 120.0, 120.0), c.rotations())
    }

    @Test
    fun `with Shift the build on screen lands on a step and the others turn as much`() {
        val c = controller(box(10.0, change("""{"rotation":100}"""), change("""{"rotation":0}""", beat = 2)))
        val state = StageRotateState()
        val drag = c.startTurn("box", state = state)
        drag.update(at(30.0), snapToSteps = true)
        assertEquals("135°", state.readout)
        assertEquals(listOf(45.0, 135.0, 35.0), c.rotations())
        // Shift counts only while it is held.
        drag.update(at(30.0), snapToSteps = false)
        assertEquals(listOf(40.0, 130.0, 30.0), c.rotations())
        drag.end(commit = true)
    }

    @Test
    fun `with Shift a build that follows its path lands on the step and still ends in the pose of the path`() {
        // The path starts to the right and ends 16.7 degrees further down.
        val curve = "M 0 0 C 100 0 200 10 300 40"
        for ((offset, turnedOffset) in listOf<Pair<Double?, Double?>>(null to null, 0.0 to 28.3)) {
            val c = controller(box(0.0, change("""{"rotation":16.7}""", path = curve, alignOffset = offset)))
            c.turn("box", degrees = 20.0, shift = true)
            val (first, second) = c.rotations()
            assertEquals(28.3, first, 1e-9, "offset $offset")
            assertEquals(45.0, second, 1e-9, "offset $offset")
            val build = c.node().builds.single() as Build.Change
            assertEquals(turnedOffset, build.alignOffset, "offset $offset")
            val path = assertNotNull(MotionPath.parse(assertNotNull(build.path)))
            assertEquals(45.0, PathAlignment.alignedEndDeg(path, first, build.alignOffset), 0.02, "offset $offset")
        }
    }

    @Test
    fun `several elements turn about their own centres and nothing moves`() {
        val moves = change("""{"frame":{"x":900},"rotation":60}""", path = "M 0 0 C 100 50 400 50 500 0").copy(alignToPath = false)
        val c = controller(box(10.0, moves, id = "a"), box(0.0, change("""{"rotation":90}""", beat = 2), id = "b"))
        val before = c.store.document
        c.turn("a", "b", degrees = 40.0, shift = true)
        assertEquals(listOf(55.0, 105.0, 105.0), c.rotations("a"))
        assertEquals(listOf(45.0, 45.0, 135.0), c.rotations("b"))
        val moved = c.node("a").builds.single() as Build.Change
        assertEquals(moves.path, moved.path)
        assertEquals(moves.set["frame"], moved.set["frame"])
        for ((old, new) in before.slides.single().nodes.zip(c.store.document.slides.single().nodes)) assertEquals(old.frame, new.frame)
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `in a mirrored container every build turns the other way`() {
        val mirrored = NodeSpec(
            id = "mirror",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 1000.0, h = 600.0),
            scale = ScaleValue.NonUniform(-1.0, 1.0),
            stack = ContainerPayload(children = listOf(box(10.0, change("""{"rotation":90}""")))),
        )
        val c = controller(mirrored)
        c.turn("box", degrees = 30.0)
        assertEquals(listOf(-20.0, 60.0, 60.0), c.rotations())
    }

    @Test
    fun `a drag back to its start changes nothing`() {
        val c = controller(box(10.0, change("""{"rotation":90.0}""")))
        val before = c.store.document
        val drag = c.startTurn("box")
        for (degrees in listOf(20.0, 50.0, 20.0, 0.0)) drag.update(at(degrees), snapToSteps = false)
        drag.end(commit = true)
        assertEquals(before, c.store.document)
        assertEquals(emptyList(), c.store.undoHistoryLabels())
    }

    @Test
    fun `a cancelled drag puts every build back`() {
        val c = controller(box(10.0, change("""{"rotation":90}""")))
        val before = c.store.document
        val drag = c.startTurn("box")
        drag.update(at(30.0), snapToSteps = false)
        assertNotEquals(before, c.store.document)
        drag.end(commit = false)
        assertEquals(before, c.store.document)
        assertFalse(c.store.canUndo)
    }

    @Test
    fun `This build and build 0 still turn alone`() {
        val turns = change("""{"rotation":90}""")
        val here = controller(box(10.0, turns), allBuilds = false)
        here.turn("box", degrees = 30.0)
        assertEquals(listOf(10.0, 120.0), here.rotations().take(2))

        val first = controller(box(10.0, turns), beat = 0)
        first.turn("box", degrees = 30.0)
        assertEquals(listOf(40.0, 90.0), first.rotations().take(2))
    }

    // ── On the stage ─────────────────────────────────────────────────────────────────────────────

    /** `⌘`-drags (`Ctrl` elsewhere) the lower right handle a quarter turn. The button stays down. */
    private fun ComposeUiTest.pullHandle(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val handle = onNodeWithTag("ciacola-stage-resize-handle-box-SE", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
        val start = handle - overlay.fetchSemanticsNode().boundsInRoot.topLeft
        // The centre of the box is at (600, 300) on the stage, drawn at half a dp per unit.
        val pivot = Offset(300f * density.density, 150f * density.density)
        val v = start - pivot
        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        overlay.performMouseInput {
            moveTo(start)
            press()
            for (step in 1..12) {
                val a = Math.toRadians(90.0 * step / 12)
                moveTo(pivot + Offset((v.x * cos(a) - v.y * sin(a)).toFloat(), (v.x * sin(a) + v.y * cos(a)).toFloat()))
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.letGo() {
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        overlay.performMouseInput {
            moveBy(Offset(3f, 3f))
            release()
        }
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()
    }

    @Test
    fun `a drag of the handle keeps the animation, in one undo step`() = runComposeUiTest {
        val c = controller(box(30.0, change("""{"rotation":0}""")))
        val before = c.store.document
        pullHandle(c)
        letGo()
        val (first, second) = c.rotations()
        assertEquals(90.0, second, 4.0) // letGo moves the pointer a little
        assertEquals(30.0, first - second, 1e-9)
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `Esc during a drag of the handle puts every build back`() = runComposeUiTest {
        val c = controller(box(30.0, change("""{"rotation":0}""")))
        val before = c.store.document
        pullHandle(c)
        assertNotEquals(before, c.store.document)
        runOnIdle { c.cancelGesture() }
        letGo()
        assertEquals(before, c.store.document)
        assertFalse(c.store.canUndo)
    }
}
