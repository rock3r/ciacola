package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Moving an element that has a motion path: the path still ends where the element ends. */
class MotionPathEndsTest {

    private val curve = "M 0 0 C 100 0 200 100 200 200"

    private fun frame(x: Double, y: Double): JsonObject =
        buildJsonObject { put("frame", buildJsonObject { put("x", x); put("y", y) }) }

    /** Moves from (100, 100) to (300, 300) on step 1, along [curve]. */
    private fun car(alignToPath: Boolean = false) = NodeSpec(
        id = "car",
        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = if (alignToPath) JsonObject(frame(300.0, 300.0) + ("rotation" to JsonPrimitive(90.0))) else frame(300.0, 300.0),
                path = curve,
                alignToPath = alignToPath,
            ),
        ),
    )

    private fun NodeSpec.change() = builds.single() as Build.Change

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "path-ends",
        title = "Path ends",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = listOf(node))),
    )

    private fun pathIssues(node: NodeSpec): List<String> =
        DeckDocumentCodec.validate(deck(node)).map { it.code }.filter { "PATH" in it }

    /** Moves from (100, 100) to (300, 100) on step 1, then to (500, 300) along [curve] on [secondBeat]. */
    private fun twoMoves(firstPath: String?, secondBeat: Int) = car().copy(
        builds = listOf(
            Build.Change(beat = 1, set = frame(300.0, 100.0), path = firstPath),
            Build.Change(beat = secondBeat, set = frame(500.0, 300.0), path = curve),
        ),
    ).also { assertEquals(emptyList(), pathIssues(it), "the paths end on the moves before the edit") }

    private fun DeckDocument.node() = slides.single().nodes.single()

    private fun pathEnd(node: NodeSpec, index: Int) = MotionPath.parse((node.builds[index] as Build.Change).path!!)!!.end

    @Test
    fun `moving the element on the step of its path moves the end of the path`() {
        val moved = JsonMergePatch.applyEditAtBeat(car(), 1, frame(350.0, 260.0))
        assertEquals("M 0 0 C 100 0 250 60 250 160", moved.change().path)
        assertEquals(emptyList(), pathIssues(moved))
    }

    @Test
    fun `moving the element before its path keeps the end on the stage`() {
        val moved = JsonMergePatch.applyEditAtBeat(car(), 0, frame(150.0, 80.0))
        assertEquals("M 0 0 C 100 0 150 120 150 220", moved.change().path)
        val end = JsonMergePatch.resolveNodeAtBeat(moved, 1).frame
        assertEquals(300.0, end?.x)
        assertEquals(300.0, end?.y)
        assertEquals(emptyList(), pathIssues(moved))
    }

    @Test
    fun `one position for every step leaves no jump at the end of the path`() {
        val moved = JsonMergePatch.applyToAllBeats(car(), frame(500.0, 100.0))
        assertEquals(MotionPath.Point(0.0, 0.0), MotionPath.parse(moved.change().path!!)!!.end)
        assertEquals(emptyList(), pathIssues(moved))
    }

    @Test
    fun `an aligned build aims its end rotation again`() {
        val moved = JsonMergePatch.applyEditAtBeat(car(alignToPath = true), 0, frame(150.0, 80.0))
        val change = moved.change()
        val aimed = PathAlignment.alignedEndDeg(MotionPath.parse(change.path!!)!!, fromDeg = 0.0, offsetDeg = null)
        assertEquals(aimed, change.set.getValue("rotation").jsonPrimitive.double, 0.01)
        assertEquals(emptyList(), pathIssues(moved))
    }

    @Test
    fun `an edit that does not move the element keeps the text of the path`() {
        val handWritten = "M0,0 C100,0 200,100 200,200"
        val node = car().let { it.copy(builds = listOf(it.change().copy(path = handWritten))) }
        val faded = JsonMergePatch.applyEditAtBeat(node, 1, buildJsonObject { put("opacity", 0.5) })
        assertEquals(handWritten, faded.change().path)
        val resized = JsonMergePatch.applyEditAtBeat(node, 0, buildJsonObject { put("frame", buildJsonObject { put("w", 120) }) })
        assertEquals(handWritten, resized.change().path)
        assertTrue(resized.frame?.w == 120.0)
    }

    @Test
    fun `deleting an earlier move leaves no jump at the end of a later path`() {
        for (firstPath in listOf(null, "M 0 0 L 200 0")) {
            val before = deck(twoMoves(firstPath, secondBeat = 2))
            val node = DeckStructureEdits.deleteBuild(before, "s0", "car", buildIndex = 0).node()
            assertEquals(MotionPath.Point(400.0, 200.0), pathEnd(node, 0), "first path: $firstPath")
            assertEquals(emptyList(), pathIssues(node), "first path: $firstPath")
            val end = JsonMergePatch.resolveNodeAtBeat(node, 2).frame
            assertEquals(500.0, end?.x)
            assertEquals(300.0, end?.y)
        }
    }

    @Test
    fun `deleting a later move keeps the text of an earlier path`() {
        val before = deck(twoMoves("M0,0 L200,0", secondBeat = 2))
        val node = DeckStructureEdits.deleteBuild(before, "s0", "car", buildIndex = 1).node()
        assertEquals("M0,0 L200,0", node.change().path)
    }

    @Test
    fun `swapping two moves on one step leaves no jump at the end of either path`() {
        val before = deck(twoMoves("M 0 0 L 200 0", secondBeat = 1))
        val node = DeckStructureEdits.moveBuild(before, "s0", "car", fromIndex = 0, toIndex = 1).node()
        assertEquals(MotionPath.Point(400.0, 200.0), pathEnd(node, 0))
        assertEquals(MotionPath.Point(-200.0, -200.0), pathEnd(node, 1))
        assertEquals(emptyList(), pathIssues(node))
    }

    private fun rotation(degrees: Double) = JsonObject(mapOf("rotation" to JsonPrimitive(degrees)))

    private fun endRotation(node: NodeSpec, index: Int) =
        (node.builds[index] as Build.Change).set.getValue("rotation").jsonPrimitive.double

    @Test
    fun `a new end rotation of one path aims the next path again`() {
        val node = car().copy(
            builds = listOf(
                Build.Change(
                    beat = 1,
                    set = JsonObject(frame(300.0, 100.0) + rotation(0.0)),
                    path = "M 0 0 L 200 0",
                    alignToPath = true,
                    alignOffset = 0.0,
                ),
                Build.Change(
                    beat = 2,
                    set = JsonObject(frame(500.0, 100.0) + rotation(0.0)),
                    path = "M 0 0 L 200 0",
                    alignToPath = true,
                ),
            ),
        )
        assertEquals(emptyList(), pathIssues(node))
        val moved = JsonMergePatch.applyEditAtBeat(node, 0, frame(100.0, 50.0))
        assertEquals(14.04, endRotation(moved, 0), 0.01)
        assertEquals(14.04, endRotation(moved, 1), 0.01, "the second path starts turned, so it ends turned")
        assertEquals("M 0 0 L 200 0", (moved.builds[1] as Build.Change).path)
        assertEquals(emptyList(), pathIssues(moved))
    }

    @Test
    fun `turning the element before its aligned path turns the end too`() {
        val node = car(alignToPath = true)
        val turned = JsonMergePatch.applyEditAtBeat(node, 0, rotation(30.0))
        assertEquals(120.0, endRotation(turned, 0), 0.01)
        assertEquals(emptyList(), pathIssues(turned))
        // The rotation of the path's own build is the author's.
        val own = JsonMergePatch.applyEditAtBeat(node, 1, rotation(10.0))
        assertEquals(10.0, endRotation(own, 0))
    }

    @Test
    fun `deleting an earlier turn aims a later aligned path again`() {
        val node = car(alignToPath = true).let { car ->
            val aligned = car.change()
            car.copy(
                builds = listOf(
                    Build.Change(beat = 1, set = rotation(45.0)),
                    aligned.copy(beat = 2, set = JsonObject(aligned.set + rotation(135.0))),
                ),
            )
        }
        assertEquals(emptyList(), pathIssues(node))
        val deleted = DeckStructureEdits.deleteBuild(deck(node), "s0", "car", buildIndex = 0).node()
        assertEquals(90.0, endRotation(deleted, 0), 0.01)
        assertEquals(emptyList(), pathIssues(deleted))
    }
}
