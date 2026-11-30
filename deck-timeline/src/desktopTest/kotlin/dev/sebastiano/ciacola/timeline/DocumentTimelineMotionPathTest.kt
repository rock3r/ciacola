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
}
