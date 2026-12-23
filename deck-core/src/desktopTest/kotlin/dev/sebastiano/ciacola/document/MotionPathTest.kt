package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Motion path parsing, tangents, point editing, "align to path" rotation and its lint. */
class MotionPathTest {

    private val eps = 1e-6

    // A quarter turn: heads right, then curves down to head straight down (clockwise, y down).
    private val quarter = "M 0 0 C 100 0 200 100 200 200"

    @Test
    fun `headings follow the direction of travel`() {
        val line = assertNotNull(MotionPath.parse("M 0 0 L 300 0"))
        assertEquals(0.0, line.headingDeg(0.5f), eps)
        val down = assertNotNull(MotionPath.parse("M 0 0 l 0 50"))
        assertEquals(90.0, down.headingDeg(0f), eps)
        val curve = assertNotNull(MotionPath.parse(quarter))
        assertEquals(0.0, curve.headingDeg(0f), 1e-6)
        assertEquals(90.0, curve.headingDeg(1f), 1e-6)
        val mid = curve.headingDeg(0.5f)
        assertTrue(mid in 20.0..70.0, "$mid")
        // Smooth along the curve: no step bigger than a couple of degrees between nearby samples.
        val samples = (0..200).map { curve.headingDeg(it / 200f) }
        assertTrue(samples.zipWithNext().all { (a, b) -> abs(b - a) < 2.5 })
    }

    @Test
    fun `headings unwrap so a full loop ends at a full turn`() {
        val loop = assertNotNull(MotionPath.parse("M 0 0 L 100 0 L 100 100 L 0 100 L 0 0 L 100 0"))
        assertEquals(0.0, loop.headingDeg(0f), eps)
        assertEquals(360.0, loop.headingDeg(1f), eps)
        // A corner between segments turns at once.
        assertEquals(0.0, loop.headingDeg(0.19f), eps)
        assertEquals(90.0, loop.headingDeg(0.21f), eps)
    }

    @Test
    fun `parsing handles relative, shorthand and closing commands`() {
        val path = assertNotNull(MotionPath.parse("m 0 0 h 10 v 10 s 10 10 20 0 t 10 10 z"))
        assertEquals(6, path.segments.size)
        assertEquals(MotionPath.Point(0.0, 0.0), path.end)
        assertNull(MotionPath.parse("nonsense"))
        assertNull(MotionPath.parse("M 0"))
        assertNull(MotionPath.parse(""))
    }

    @Test
    fun `handles edit anchors and controls and serialise back`() {
        val path = assertNotNull(MotionPath.parse(quarter))
        val handles = path.handles()
        assertEquals(listOf(false, false, true), handles.map { it.isAnchor })
        val moved = path.withPoint(handles[1].index, MotionPath.Point(250.5, 99.994))
        assertEquals("M 0 0 C 100 0 250.5 99.99 200 200", moved.toSvg())
        val again = assertNotNull(MotionPath.parse(moved.toSvg()))
        assertEquals(moved.toSvg(), again.toSvg())
        val relative = assertNotNull(MotionPath.parse("M 0 0 l 10 0 q 10 0 10 10"))
        assertEquals("M 0 0 L 10 0 Q 20 0 20 10", relative.toSvg())
    }

    @Test
    fun `alignment keeps the start pose, follows the turn and eases into the end rotation`() {
        val path = assertNotNull(MotionPath.parse(quarter))
        val end = PathAlignment.alignedEndDeg(path, fromDeg = 10.0, offsetDeg = null)
        assertEquals(100.0, end, 1e-6)
        // With the end set to the aligned pose, the node turns exactly with the path.
        for (t in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val r = PathAlignment.rotationDeg(path, t, fromDeg = 10.0, toDeg = end, offsetDeg = null)
            assertEquals(10.0 + path.headingDeg(t) - path.headingDeg(0f), r, 1e-9)
        }
        // A mismatched end rotation never pops: both ends match the build's own rotations.
        assertEquals(10.0, PathAlignment.rotationDeg(path, 0f, 10.0, 0.0, null), 1e-9)
        assertEquals(0.0, PathAlignment.rotationDeg(path, 1f, 10.0, 0.0, null), 1e-9)
        // An offset faces the node along the path; it eases in from the start pose.
        assertEquals(10.0, PathAlignment.rotationDeg(path, 0f, 10.0, 180.0, 90.0), 1e-9)
        assertEquals(180.0, PathAlignment.rotationDeg(path, 1f, 10.0, 180.0, 90.0), 1e-9)
        assertEquals(180.0, PathAlignment.alignedEndDeg(path, 10.0, 90.0), 1e-6)
    }

    @Test
    fun `alignment is a pure function of progress`() {
        val path = assertNotNull(MotionPath.parse("M 0 0 C 80 -120 220 120 300 0 S 500 -80 600 40"))
        val ts = (0..64).map { it / 64f }
        val forward = ts.map { PathAlignment.rotationDeg(path, it, 0.0, 30.0, null) }
        val backward = ts.reversed().map { PathAlignment.rotationDeg(path, it, 0.0, 30.0, null) }.reversed()
        assertEquals(forward, backward)
        val reparsed = assertNotNull(MotionPath.parse("M 0 0 C 80 -120 220 120 300 0 S 500 -80 600 40"))
        assertEquals(forward, ts.map { PathAlignment.rotationDeg(reparsed, it, 0.0, 30.0, null) })
    }

    private fun doc(change: Build.Change, rotation: Double = 0.0) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "path-deck",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "car",
                        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
                        rotation = rotation,
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(change),
                    ),
                ),
            ),
        ),
    )

    private fun move(rotation: Double? = null, align: Boolean = true, offset: Double? = null, path: String? = quarter) = Build.Change(
        beat = 1,
        set = buildJsonObject {
            put("frame", buildJsonObject { put("x", 300); put("y", 300) })
            if (rotation != null) put("rotation", rotation)
        },
        path = path,
        alignToPath = align,
        alignOffset = offset,
    )

    @Test
    fun `align fields round-trip canonically and lint`() {
        val d = doc(move(rotation = 90.0, offset = null))
        val printed = CanonicalJson.print(d)
        assertTrue("\"alignToPath\": true" in printed, printed)
        assertEquals(printed, CanonicalJson.print(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document))
        assertTrue("alignToPath" !in CanonicalJson.print(doc(move(align = false))))

        fun codes(change: Build.Change, rotation: Double = 0.0) = DeckDocumentCodec.validate(doc(change, rotation)).map { it.code }
        assertTrue("PATH_ALIGN_END_ROTATION" !in codes(move(rotation = 90.0)))
        assertTrue("PATH_ALIGN_END_ROTATION" in codes(move(rotation = null)))
        assertTrue("PATH_ALIGN_END_ROTATION" !in codes(move(rotation = 135.0), rotation = 45.0))
        assertTrue("PATH_ALIGN_WITHOUT_PATH" in codes(Build.Change(beat = 1, set = buildJsonObject { put("opacity", JsonPrimitive(0.5)) }, alignToPath = true)))
        assertTrue("PATH_ALIGN_OFFSET_IGNORED" in codes(move(align = false, offset = 90.0)))
    }

    private fun abs(v: Double) = kotlin.math.abs(v)

    /** Runs [block] on its own thread and fails if it has not finished within [seconds]. */
    private fun <T> withinSeconds(seconds: Long, block: () -> T): T {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
        try {
            return pool.submit(java.util.concurrent.Callable(block)).get(seconds, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            throw AssertionError("did not finish within $seconds s", e)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `numbers after a close are malformed, not an endless close`() {
        for (data in listOf("M 0 0 Z 1", "M 0 0 z 1 2", "M 0 0 L 10 10 Z 5 5 L 1 1", "M 0 0 Z Z 3", "m 0 0 l 5 5 z 7")) {
            assertNull(withinSeconds(5) { MotionPath.parse(data) }, data)
        }
        // A close followed by a new command still parses.
        assertNotNull(MotionPath.parse("M 0 0 L 10 0 Z M 5 5 L 6 6"))
        assertNotNull(MotionPath.parse("M 0 0 L 10 0 Z"))
    }

    @Test
    fun `validation reports a malformed aligned path instead of hanging`() {
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "bad-path",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "car",
                            frame = FrameSpec(0.0, 0.0, 10.0, 10.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(Build.Change(beat = 1, set = buildJsonObject { }, path = "M 0 0 Z 1", alignToPath = true)),
                        ),
                    ),
                ),
            ),
        )
        val codes = withinSeconds(5) { DeckDocumentCodec.validate(doc).map { it.code } }
        assertTrue("INVALID_MOTION_PATH" in codes, "$codes")
        // The path exists; it just does not parse, so "needs a path" would be misleading.
        assertTrue("PATH_ALIGN_WITHOUT_PATH" !in codes, "$codes")
        assertEquals(codes.sorted(), withinSeconds(5) { IncrementalDeckValidator().validate(doc).map { it.code }.sorted() })
    }

    private fun moveCodes(path: String): List<String> = DeckDocumentCodec.validate(
        DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "arc-path",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "car",
                            frame = FrameSpec(0.0, 0.0, 10.0, 10.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(
                                Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("x", 100) }) }, path = path),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ).map { it.code }

    @Test
    fun `arc flags need no separators`() {
        val arc = assertNotNull(MotionPath.parse("M0 0a50 50 0 0110 10"))
        assertEquals(
            MotionPath.Segment.Arc(50.0, 50.0, 0.0, largeArc = false, sweep = true, end = MotionPath.Point(10.0, 10.0)),
            arc.segments[1],
        )
        // The second arc has no command letter, and its numbers touch the flags.
        val two = assertNotNull(MotionPath.parse("M0 0a10 10 0 0120 0 10 10 0 01.5.5"))
        assertEquals(3, two.segments.size)
        assertEquals(MotionPath.Point(20.5, 0.5), two.end)
        // Separated flags still read the same.
        assertEquals(arc.toSvg(), assertNotNull(MotionPath.parse("M 0 0 A 50,50 0 0 1 10,10")).toSvg())
    }

    @Test
    fun `a move along an arc with compact flags is a valid path`() {
        val codes = moveCodes("M0 0a50 50 0 01100 0")
        assertTrue("INVALID_MOTION_PATH" !in codes && "MOTION_PATH_ENDPOINT_MISMATCH" !in codes, "$codes")
    }

    @Test
    fun `a path with units is reported because playback cannot read it`() {
        assertNull(MotionPath.parse("M 0 0 L 100px 0px"))
        val codes = moveCodes("M 0 0 L 100px 0px")
        assertTrue("INVALID_MOTION_PATH" in codes, "$codes")
    }
}
