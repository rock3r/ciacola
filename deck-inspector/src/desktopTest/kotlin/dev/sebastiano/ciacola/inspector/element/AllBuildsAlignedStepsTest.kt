package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.explicitPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * A move or a resize on all builds of an element that its container aligns on some steps: it stays
 * aligned there, and only the steps with a position move.
 */
class AllBuildsAlignedStepsTest {

    private val size = FrameSpec(w = 200.0, h = 80.0)
    private val placed = size.copy(x = 100.0, y = 100.0)

    private fun box(frame: FrameSpec, vararg builds: Build, id: String = "box") = NodeSpec(
        id = id,
        frame = frame,
        align = "center",
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun change(beat: Int, frame: String, path: String? = null) =
        Build.Change(beat = beat, set = Json.parseToJsonElement("""{"frame":$frame}""").jsonObject, path = path)

    private fun reset(beat: Int) = change(beat, """{"x":null,"y":null}""")

    /** Opens step [beat] with all builds on. The stage draws an aligned box at (860, 500). */
    private fun controller(beat: Int, vararg nodes: NodeSpec): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "aligned-steps",
            title = "Aligned steps",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = List(4) { BeatSpec() }, nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            stageBoundsProvider = { Rect(860f, 500f, 1060f, 580f) }
            selectLocation("s1", beat)
            selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
            editAllBuilds = true
        }
    }

    private fun DocumentElementInspectorController.node(id: String = "box") =
        store.document.slides.single().nodes.single { it.id == id }

    /** The position on step [beat], or `null` when the container aligns the box there. */
    private fun DocumentElementInspectorController.position(beat: Int, id: String = "box"): Vec2? =
        JsonMergePatch.resolveNodeAtBeat(node(id), beat).frame.explicitPosition

    private fun nudged(beat: Int, node: NodeSpec, dx: Double, dy: Double) =
        controller(beat, node).also { assertTrue(it.nudgeSelectedNodes(dx, dy)) }

    @Test
    fun `an element aligned on the first step stays aligned there`() {
        // Also on a step after the change that gives the position.
        for (beat in 1..2) {
            val node = box(size, change(1, """{"x":500,"y":160}"""))
            val c = nudged(beat, node, 10.0, 20.0)
            assertEquals(size, c.node().frame, "edited on step $beat")
            assertEquals(Vec2(510.0, 180.0), c.position(1), "edited on step $beat")
            c.store.undo()
            assertEquals(node, c.node())
            assertFalse(c.store.canUndo, "one nudge is one undo step")
        }
    }

    @Test
    fun `a reset on another step stays a reset`() {
        for (reset in listOf(reset(1), change(1, "null"))) {
            val c = nudged(2, box(placed, reset, change(2, """{"x":300,"y":300}""")), 10.0, 0.0)
            assertEquals(Vec2(110.0, 100.0), c.position(0))
            assertEquals(reset, c.node().builds[0])
            assertEquals(Vec2(310.0, 300.0), c.position(2))
        }
        val later = nudged(1, box(placed, reset(2)), 10.0, 0.0)
        assertEquals(Vec2(110.0, 100.0), later.position(1))
        assertNull(later.position(2))
    }

    @Test
    fun `a change that sets one axis moves on both`() {
        // The other coordinate counts as zero, and a later change inherits it.
        val oneAxis = nudged(1, box(size, change(1, """{"x":500}"""), change(2, """{"x":700}""")), 0.0, 20.0)
        assertNull(oneAxis.position(0))
        assertEquals(Vec2(500.0, 20.0), oneAxis.position(1))
        assertEquals(change(2, """{"x":700}"""), oneAxis.node().builds[1])
        assertEquals(Vec2(700.0, 20.0), oneAxis.position(2))

        val inherited = nudged(2, box(size, change(1, """{"x":500}"""), change(2, """{"y":300}""")), 10.0, 20.0)
        assertNull(inherited.position(0))
        assertEquals(Vec2(510.0, 20.0), inherited.position(1))
        assertEquals(Vec2(510.0, 320.0), inherited.position(2))
    }

    @Test
    fun `a reset of the only coordinate still aligns the element`() {
        val c = nudged(2, box(size.copy(x = 100.0), change(1, """{"x":null}"""), change(2, """{"x":300,"y":300}""")), 0.0, 20.0)
        assertEquals(Vec2(100.0, 20.0), c.position(0))
        assertNull(c.position(1))
        assertEquals(Vec2(300.0, 320.0), c.position(2))
    }

    @Test
    fun `a reset before a move on the active step stays a reset`() {
        val c = nudged(1, box(placed, reset(1), change(1, """{"x":300,"y":300}""")), 10.0, 0.0)
        assertEquals(Vec2(110.0, 100.0), c.position(0))
        assertEquals(reset(1), c.node().builds[0])
        assertEquals(Vec2(310.0, 300.0), c.position(1))
    }

    @Test
    fun `the aligned place that the active step shows moves from where it is`() {
        // The reset on step 1 is what step 2 shows.
        val inherited = nudged(2, box(placed, reset(1)), 10.0, 0.0)
        assertEquals(Vec2(110.0, 100.0), inherited.position(0))
        assertEquals(Vec2(870.0, 500.0), inherited.position(1))
        assertEquals(Vec2(870.0, 500.0), inherited.position(2))

        // The first step is what step 1 shows. A later reset keeps its alignment.
        val fromBase = nudged(1, box(size, change(2, """{"x":500}"""), reset(3)), 10.0, 0.0)
        assertEquals(Vec2(870.0, 500.0), fromBase.position(0))
        assertEquals(Vec2(510.0, 0.0), fromBase.position(2), "the second coordinate still counts as zero")
        assertNull(fromBase.position(3))
    }

    @Test
    fun `a resize from the left edge changes the size of an aligned step but not its alignment`() {
        val c = controller(1, box(size, change(1, """{"x":500,"y":160}"""), reset(2)))
        assertTrue(c.beginResizeGesture("box", FrameSpec(500.0, 160.0, 200.0, 80.0)))
        assertTrue(c.updateResizeGesture("box", FrameSpec(490.0, 160.0, 210.0, 80.0)))
        assertTrue(c.updateResizeGesture("box", FrameSpec(480.0, 150.0, 220.0, 90.0)))
        c.commitResizeGesture()
        assertEquals(FrameSpec(w = 220.0, h = 90.0), c.node().frame)
        assertEquals(FrameSpec(480.0, 150.0, 220.0, 90.0), JsonMergePatch.resolveNodeAtBeat(c.node(), 1).frame)
        assertEquals(FrameSpec(w = 220.0, h = 90.0), JsonMergePatch.resolveNodeAtBeat(c.node(), 2).frame)
    }

    @Test
    fun `a group resize keeps an aligned step aligned`() {
        val c = controller(1, box(size, change(1, """{"x":500,"y":160}""")), box(FrameSpec(700.0, 160.0, 100.0, 80.0), id = "other"))
        val starts = mapOf("box" to Rect(500f, 160f, 700f, 240f), "other" to Rect(700f, 160f, 800f, 240f))
        assertTrue(c.beginGroupResizeGesture(2))
        assertTrue(c.updateGroupResizeGesture(Rect(500f, 160f, 800f, 240f), Rect(200f, 160f, 800f, 240f), starts))
        c.endGroupResizeGesture(commit = true)
        assertNull(c.position(0))
        assertEquals(400.0, c.node().frame?.w)
        assertEquals(Vec2(200.0, 160.0), c.position(1))
        assertEquals(Vec2(600.0, 160.0), c.position(0, "other"))
    }

    @Test
    fun `a motion path from an aligned place still ends where the element ends`() {
        val c = nudged(1, box(size, change(1, """{"x":500,"y":160}""", path = "M 0 0 L 500 160")), 10.0, 20.0)
        assertNull(c.position(0))
        assertEquals("M 0 0 L 510 180", (c.node().builds.single() as Build.Change).path)
        assertTrue(DeckDocumentCodec.validate(c.store.document).none { it.code == "MOTION_PATH_ENDPOINT_MISMATCH" })
    }

    /** Moves right by 200 to [x] on step [beat], turned to its path. */
    private fun aimed(beat: Int, x: Int, offset: Double?) = Build.Change(
        beat = beat,
        set = Json.parseToJsonElement("""{"frame":{"x":$x,"y":0},"rotation":0}""").jsonObject,
        path = "M 0 0 L 200 0",
        alignToPath = true,
        alignOffset = offset,
    )

    @Test
    fun `a new end rotation of a path from an aligned place turns the paths after it`() {
        val third = aimed(3, 600, offset = 0.0)
        val c = nudged(1, box(size, aimed(1, 200, offset = 0.0), aimed(2, 400, offset = null), third), 0.0, 20.0)
        // The first path now goes 200 right and 20 down, at 5.71 degrees.
        assertEquals("M 0 0 L 200 20", (c.node().builds[0] as Build.Change).path)
        assertEquals(5.71, JsonMergePatch.resolveNodeAtBeat(c.node(), 1).rotation, 0.001)
        // The second path keeps its way and the rotation it starts with. The third one faces along its own path.
        assertEquals("M 0 0 L 200 0", (c.node().builds[1] as Build.Change).path)
        assertEquals(5.71, JsonMergePatch.resolveNodeAtBeat(c.node(), 2).rotation, 0.001)
        assertEquals(third.set["rotation"], (c.node().builds[2] as Build.Change).set["rotation"])
    }
}
