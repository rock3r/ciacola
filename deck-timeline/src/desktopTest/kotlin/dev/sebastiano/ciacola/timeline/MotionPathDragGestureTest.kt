package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPath.Point
import dev.sebastiano.ciacola.document.MotionPath.Segment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A drag on the stage path handles depends only on where the pointer is, not on how many events
 * it took to get there, and which path shows depends on what is selected.
 */
class MotionPathDragGestureTest {

    private fun doc(path: String?, alignToPath: Boolean = false, vararg extra: NodeSpec) = DeckDocument(
        id = "drag",
        title = "Drag",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "car",
                        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 400) }) },
                                path = path,
                                alignToPath = alignToPath,
                            ),
                        ),
                    ),
                ) + extra,
            ),
        ),
    )

    private fun DeckDocument.carBuild() = slides.single().nodes.first { it.id == "car" }.builds.single() as Build.Change

    private fun target(d: DeckDocument) = assertNotNull(motionPathEditTarget(d, "s0", null, setOf("car"), readOnly = false))

    /** Runs one gesture through the controller, with one event per pointer position. */
    private fun gesture(d: DeckDocument, hit: (MotionPathEditTarget) -> MotionPathHit, events: List<Point>, shift: Boolean): DeckDocument {
        val store = DeckDocumentStore(d, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val actions = ControllerMotionPathActions(controller)
        val t = target(store.document)
        val h = hit(t)
        check(actions.begin())
        for (p in events) actions.drag(t, h, p, keepOnTangent = shift)
        actions.end()
        return store.document
    }

    // Every segment kind (from absolute and relative commands), a smooth cubic join, a smooth Q/T
    // join, a control on its own anchor, and an arc.
    private val paths = listOf(
        "M 0 0 L 100 0 H 200 V 100 C 250 100 300 150 300 200 S 350 300 400 300",
        "m 0 0 q 50 -50 100 0 t 100 0 t 100 300",
        "M 0 0 C 0 0 200 100 200 200 C 200 300 400 300 400 300",
        "M 0 0 L 100 100 A 50 50 0 0 1 200 100 L 400 300",
    )

    @Test
    fun `many small events and one big event give the same path, for every handle, with and without Shift`() {
        val random = Random(375)
        for (svg in paths) {
            for (aligned in listOf(false, true)) {
                val d = doc(svg, alignToPath = aligned)
                val handles = motionPathHandles(target(d))
                for (h in handles) {
                    for (shift in listOf(false, true)) {
                        val final = Point(h.point.x - 37.0, h.point.y + 53.0)
                        // A wandering hand: overshoots past the anchor and back, then lands on [final].
                        val walk = List(24) {
                            Point(h.point.x + random.nextDouble(-160.0, 160.0), h.point.y + random.nextDouble(-160.0, 160.0))
                        } + final
                        val pick = { t: MotionPathEditTarget -> motionPathHandles(t).first { it.handleIndex == h.handleIndex && it.kind == h.kind } }
                        val many = gesture(d, pick, walk, shift)
                        val one = gesture(d, pick, listOf(final), shift)
                        assertEquals(one.carBuild(), many.carBuild(), "$svg aligned=$aligned ${h.kind} ${h.handleIndex} shift=$shift")
                    }
                }
            }
        }
    }

    @Test
    fun `bending a straight move gives the same path for many events or one`() {
        val d = doc(null)
        val bend = { t: MotionPathEditTarget -> motionPathHandles(t).single() }
        val final = Point(150.0, 20.0)
        val walk = List(20) { k -> Point(200.0 - k * 7.0, 150.0 + k * 11.0) } + final
        assertEquals(gesture(d, bend, listOf(final), false).carBuild(), gesture(d, bend, walk, false).carBuild())
    }

    @Test
    fun `Shift keeps a control on its tangent after it reaches its anchor`() {
        val d = doc("M 0 0 C 100 0 200 100 200 200")
        val c1 = { t: MotionPathEditTarget -> motionPathHandles(t).first { it.kind == MotionPathHit.Kind.Control } }
        val after = gesture(d, c1, listOf(Point(-10.0, 20.0), Point(-20.0, 30.0)), shift = true)
        val path = assertNotNull(MotionPath.parse(after.carBuild().path!!))
        assertEquals(Point(0.0, 0.0), (path.segments[1] as Segment.Cubic).c1, "the control stays clamped on its anchor")
        // And it comes back out along the same direction.
        val back = gesture(d, c1, listOf(Point(-10.0, 20.0), Point(-20.0, 30.0), Point(60.0, 25.0)), shift = true)
        assertEquals(Point(60.0, 0.0), (MotionPath.parse(back.carBuild().path!!)!!.segments[1] as Segment.Cubic).c1)
    }

    @Test
    fun `a smooth point stays smooth when a control passes through its anchor mid-drag`() {
        val d = doc("M 0 0 C 50 -100 150 -50 200 0 C 250 50 350 100 400 0")
        val c2 = { t: MotionPathEditTarget -> motionPathHandles(t).first { it.kind == MotionPathHit.Kind.Control && it.point == Point(150.0, -50.0) } }
        // The hand crosses the anchor at (200, 0) on the way to the far side.
        val walk = listOf(Point(180.0, -20.0), Point(200.0, 0.0), Point(220.0, 30.0), Point(140.0, -60.0))
        val many = gesture(d, c2, walk, shift = false)
        val one = gesture(d, c2, listOf(Point(140.0, -60.0)), shift = false)
        assertEquals(one.carBuild(), many.carBuild())
    }

    // ── Which path shows ─────────────────────────────────────────────────────────────────────────

    private val other = NodeSpec(
        id = "bus",
        frame = FrameSpec(100.0, 600.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 600) }) },
                path = "M 0 0 L 400 0",
            ),
        ),
    )

    @Test
    fun `several elements selected on the stage show no path, even with a timeline row selected`() {
        val d = doc("M 0 0 L 400 300", false, other)
        val store = DeckDocumentStore(d, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val carTrack = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().first { it.nodeId == "car" }
        assertNull(motionPathEditTarget(d, "s0", carTrack, setOf("car", "bus"), readOnly = false))
        assertEquals("bus", motionPathEditTarget(d, "s0", carTrack, setOf("bus"), readOnly = false)?.ref?.nodeId, "the stage selection wins")
        assertEquals("car", motionPathEditTarget(d, "s0", carTrack, emptySet(), readOnly = false)?.ref?.nodeId, "nothing on stage: the row")
    }

    @Test
    fun `several timeline rows selected show no path`() {
        val d = doc("M 0 0 L 400 300", false, other)
        val store = DeckDocumentStore(d, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        val ids = controller.snapshot.trackRefsByTrackId.entries
            .filter { (_, r) -> r is DocumentTimelineTrackRef.SlideBuildTrack }
            .map { it.key }
        controller.selectTrack(ids.first())
        assertNotNull(
            motionPathEditTarget(store.document, "s0", controller.selectedTrackRef(), emptySet(), false, controller.hasMultiRowSelection),
            "one row: its path shows",
        )
        controller.selectAllTracks(ids)
        assertEquals(true, controller.hasMultiRowSelection)
        assertNull(motionPathEditTarget(store.document, "s0", controller.selectedTrackRef(), emptySet(), false, controller.hasMultiRowSelection))
        assertNull(motionPathEditTarget(store.document, "s0", controller.selectedTrackRef(), setOf("car"), false, controller.hasMultiRowSelection))
    }
}
