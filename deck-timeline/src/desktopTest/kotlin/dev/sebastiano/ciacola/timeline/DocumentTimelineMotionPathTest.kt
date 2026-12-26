package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Studio motion path edits: align to path and dragging path points. */
class DocumentTimelineMotionPathTest {

    private fun doc() = DeckDocument(
        id = "path-studio",
        title = "Path",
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
                        rotation = 10.0,
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("frame", buildJsonObject { put("x", 300); put("y", 300) }) },
                                path = "M 0 0 C 100 0 200 100 200 200",
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun DeckDocument.change() = slides.single().nodes.single().builds.single() as Build.Change

    @Test
    fun `align to path sets the aligned end rotation and turns off cleanly`() {
        val on = DocumentTimelineMotionPathEdits.setAlign(doc(), "s0", "car", 0, align = true, offsetDeg = null)
        assertTrue(on.change().alignToPath)
        assertEquals(100.0, on.change().set.getValue("rotation").jsonPrimitive.double, 1e-6)
        assertTrue(DeckDocumentCodec.validate(on).none { it.code.startsWith("PATH_ALIGN") }, "${DeckDocumentCodec.validate(on)}")

        val facing = DocumentTimelineMotionPathEdits.setAlign(on, "s0", "car", 0, align = true, offsetDeg = 90.0)
        assertEquals(90.0, facing.change().alignOffset)
        assertEquals(180.0, facing.change().set.getValue("rotation").jsonPrimitive.double, 1e-6)

        val off = DocumentTimelineMotionPathEdits.setAlign(facing, "s0", "car", 0, align = false, offsetDeg = null)
        assertFalse(off.change().alignToPath)
        assertNull(off.change().alignOffset)
        assertEquals(doc(), off, "the end rotation that Align to path wrote goes too")
    }

    private fun setAlign(doc: DeckDocument, on: Boolean, build: Int = 0, offsetDeg: Double? = null) =
        DocumentTimelineMotionPathEdits.setAlign(doc, "s0", "car", build, align = on, offsetDeg = offsetDeg)

    private fun DeckDocument.withCar(edit: (NodeSpec) -> NodeSpec) =
        copy(slides = slides.map { slide -> slide.copy(nodes = slide.nodes.map(edit)) })

    private fun DeckDocument.withChange(edit: (Build.Change) -> Build.Change) =
        withCar { car -> car.copy(builds = car.builds.map { edit(it as Build.Change) }) }

    @Test
    fun `turning align to path off after the path was edited leaves the path edit alone`() {
        val end = MotionPath.parse(doc().change().path!!)!!.handles().last().index
        fun moved(doc: DeckDocument) = DocumentTimelineMotionPathEdits.movePoint(doc, "s0", "car", 0, end, MotionPath.Point(250.0, 120.0))
        for (offset in listOf(null, 90.0)) {
            val edited = moved(setAlign(doc(), on = true, offsetDeg = offset))
            assertTrue("rotation" in edited.change().set)
            assertEquals(moved(doc()), setAlign(edited, on = false), "offset $offset")
        }
    }

    @Test
    fun `a move that only sets the aligned rotation stays when align to path is turned off`() {
        // A path that comes back to where it starts needs no frame.
        val loop = doc().withChange { it.copy(set = JsonObject(emptyMap()), path = "M 0 0 C 100 0 0 -100 0 0") }
        val on = setAlign(loop, on = true)
        assertEquals(setOf("rotation"), on.change().set.keys)
        assertEquals(loop, setAlign(on, on = false))
    }

    @Test
    fun `a later aligned move aims again when an earlier one stops aligning`() {
        val two = doc().withCar { car ->
            val second = Build.Change(
                beat = 2,
                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 500) }) },
                path = "M 0 0 C 100 0 200 100 200 200",
            )
            car.copy(builds = car.builds + second)
        }.let { d -> d.copy(slides = d.slides.map { it.copy(beats = listOf(BeatSpec(), BeatSpec(), BeatSpec())) }) }
        val both = setAlign(setAlign(two, on = true), on = true, build = 1)
        assertEquals(setAlign(two, on = true, build = 1), setAlign(both, on = false))
    }

    /** A guard: this also holds without the clean-up of the aligned rotation. */
    @Test
    fun `turning align to path off keeps an end rotation that somebody chose`() {
        val on = setAlign(doc(), on = true)
        val chosen = on.withCar { ChangePropertyEdits.withValue(it, 0, ChangePropertyEdits.Property.Rotation, 0, 45.0) }
        assertEquals(JsonPrimitive(45.0), setAlign(chosen, on = false).change().set["rotation"])

        // A move that does not align keeps its rotation, also when it is the one the path would give.
        val own = on.withChange { it.copy(alignToPath = false) }
        assertEquals(own, setAlign(own, on = false))
    }

    @Test
    fun `turning align to path off is one undo step`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "car" }
        assertTrue(controller.setPathAlign(ref, true, 90.0))
        val aligned = store.document
        assertTrue(controller.setPathAlign(ref, false, 90.0))
        assertEquals(doc(), store.document)
        store.undo()
        assertEquals(aligned, store.document)
    }

    @Test
    fun `dragging the end anchor moves the ghost end and keeps the path valid`() {
        val aligned = DocumentTimelineMotionPathEdits.setAlign(doc(), "s0", "car", 0, align = true, offsetDeg = null)
        val handles = MotionPath.parse(aligned.change().path!!)!!.handles()
        val end = handles.last()
        val moved = DocumentTimelineMotionPathEdits.movePoint(aligned, "s0", "car", 0, end.index, MotionPath.Point(250.0, 120.0))
        val change = moved.change()
        assertEquals("M 0 0 C 100 0 200 100 250 120", change.path)
        val frame = change.set.getValue("frame") as JsonObject
        assertEquals(JsonPrimitive(350.0), frame["x"])
        assertEquals(JsonPrimitive(220.0), frame["y"])
        val issues = DeckDocumentCodec.validate(moved).map { it.code }
        assertTrue("MOTION_PATH_ENDPOINT_MISMATCH" !in issues && "PATH_ALIGN_END_ROTATION" !in issues, "$issues")

        // A control point only reshapes the path.
        val curved = DocumentTimelineMotionPathEdits.movePoint(moved, "s0", "car", 0, handles.first().index, MotionPath.Point(0.0, -80.0))
        assertEquals("M 0 0 C 0 -80 200 100 250 120", curved.change().path)
        assertEquals(frame, curved.change().set.getValue("frame"))
    }

    @Test
    fun `dragging the end of one path keeps the end of the next path in place`() {
        val base = doc()
        val slide = base.slides.single()
        val car = slide.nodes.single()
        val second = Build.Change(
            beat = 2,
            set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 300) }) },
            path = "M 0 0 L 200 0",
        )
        val twoPaths = base.copy(
            slides = listOf(
                slide.copy(
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(car.copy(builds = car.builds + second)),
                ),
            ),
        )
        val end = MotionPath.parse(base.change().path!!)!!.handles().last()
        val moved = DocumentTimelineMotionPathEdits.movePoint(twoPaths, "s0", "car", 0, end.index, MotionPath.Point(250.0, 120.0))
        val builds = moved.slides.single().nodes.single().builds.map { it as Build.Change }
        assertEquals("M 0 0 C 100 0 200 100 250 120", builds[0].path)
        // The first move now ends at (350, 220), and the second still ends at (500, 300).
        assertEquals("M 0 0 L 150 80", builds[1].path)
        assertEquals(second.set, builds[1].set)
        assertTrue(DeckDocumentCodec.validate(moved).none { it.code == "MOTION_PATH_ENDPOINT_MISMATCH" })
    }

    @Test
    fun `path edits go through the controller and undo`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "car" }
        assertTrue(controller.setPathAlign(ref, true, null))
        assertTrue(store.document.change().alignToPath)
        store.undo()
        assertFalse(store.document.change().alignToPath)
    }

    @Test
    fun `duplicating a move in the timeline leaves no jump at the end of the copy`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertTrue(controller.duplicateBuild("s0", "car", 0))
        val node = store.document.slides.single().nodes.single()
        val copy = node.builds[1] as Build.Change
        assertEquals("M 0 0 C 100 0 0 -100 0 0", copy.path)
        assertEquals(doc().change(), node.builds[0])
        assertTrue(DeckDocumentCodec.validate(store.document).none { it.code == "MOTION_PATH_ENDPOINT_MISMATCH" })
        // The end point of the copy is still there to drag on the stage.
        val end = MotionPath.parse(copy.path!!)!!.handles().last()
        val dragged = DocumentTimelineMotionPathEdits.movePoint(store.document, "s0", "car", 1, end.index, MotionPath.Point(50.0, 0.0))
        val set = (dragged.slides.single().nodes.single().builds[1] as Build.Change).set
        assertEquals(JsonPrimitive(350.0), (set.getValue("frame") as JsonObject)["x"])
        store.undo()
        assertEquals(doc(), store.document, "one undo removes the copy")
    }

    private fun straightDoc() = doc().let { d ->
        d.copy(slides = d.slides.map { slide -> slide.copy(nodes = slide.nodes.map { it.copy(builds = it.builds.map { b -> (b as Build.Change).copy(path = null) }) }) })
    }

    private fun carRef() = MotionPathBuildRef("s0", "car", 0)

    @Test
    fun `bending a straight move writes a curve with the same start and end`() {
        val node = straightDoc().slides.single().nodes.single()
        assertEquals(MotionPath.Point(200.0, 200.0), DocumentTimelineMotionPathEdits.straightMoveEnd(node, 0))
        val bent = DocumentTimelineMotionPathEdits.bendStraightMove(straightDoc(), "s0", "car", 0, MotionPath.Point(150.0, 50.0))
        val path = MotionPath.parse(bent.change().path!!)!!
        assertEquals(MotionPath.Point(200.0, 200.0), path.end)
        assertEquals(straightDoc().change().set, bent.change().set, "the end frame does not move")
        assertTrue("MOTION_PATH_ENDPOINT_MISMATCH" !in DeckDocumentCodec.validate(bent).map { it.code })
        // Once it has a path, the build is no longer a straight move.
        assertNull(DocumentTimelineMotionPathEdits.straightMoveEnd(bent.slides.single().nodes.single(), 0))
    }

    @Test
    fun `one drag is one undo step, and redo brings it back`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val original = store.document.change()
        val end = MotionPath.parse(original.path!!)!!.handles().last().index
        assertTrue(controller.beginGesture(MOTION_PATH_EDIT_LABEL))
        for (k in 1..5) {
            controller.editMotionPath(carRef(), MOTION_PATH_EDIT_LABEL, useActiveGesture = true) {
                MotionPathEditing.moveAnchor(it, end, MotionPath.Point(200.0 + k * 10, 200.0))
            }
        }
        controller.commitActiveGesture()
        val dragged = store.document.change()
        assertEquals("M 0 0 C 100 0 250 100 250 200", dragged.path, "the end anchor carries its control")
        assertEquals(JsonPrimitive(350.0), (dragged.set.getValue("frame") as JsonObject)["x"])
        store.undo()
        assertEquals(original, store.document.change(), "one undo restores the path and the end frame")
        store.redo()
        assertEquals(dragged, store.document.change())
    }

    @Test
    fun `undo after a bend restores the straight move`() {
        val store = DeckDocumentStore(straightDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertTrue(controller.beginGesture(MOTION_PATH_EDIT_LABEL))
        controller.bendStraightMove(carRef(), MotionPath.Point(120.0, 60.0))
        controller.bendStraightMove(carRef(), MotionPath.Point(150.0, 40.0))
        controller.commitActiveGesture()
        assertTrue(store.document.change().path != null)
        store.undo()
        assertNull(store.document.change().path)
    }

    @Test
    fun `adding, removing and toggling points are single undo steps`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val original = store.document.change().path
        assertTrue(controller.editMotionPath(carRef(), "Add point") { MotionPathEditing.insertPoint(it, 1, 0.5) })
        val added = MotionPath.parse(store.document.change().path!!)!!
        val mid = MotionPathEditing.anchorIndexOf(added, 1)
        assertTrue(controller.editMotionPath(carRef(), "Corner point") { MotionPathEditing.makeCorner(it, mid) })
        assertFalse(MotionPathEditing.isSmooth(MotionPath.parse(store.document.change().path!!)!!, mid))
        assertTrue(controller.editMotionPath(carRef(), "Smooth point") { MotionPathEditing.makeSmooth(it, mid) })
        assertTrue(MotionPathEditing.isSmooth(MotionPath.parse(store.document.change().path!!)!!, mid))
        assertTrue(controller.editMotionPath(carRef(), "Delete point") { MotionPathEditing.removePoint(it, mid) })
        assertEquals(1, MotionPath.parse(store.document.change().path!!)!!.handles().count { it.isAnchor })
        repeat(4) { store.undo() }
        assertEquals(original, store.document.change().path, "four edits, four undo steps")
    }
}
