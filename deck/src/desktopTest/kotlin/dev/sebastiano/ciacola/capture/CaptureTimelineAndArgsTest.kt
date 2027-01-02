package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.decks.DeckAgentCliCapture
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.SlideSectionBar
import dev.sebastiano.ciacola.timeline.StateTimeSpan
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureTimelineAndArgsTest {

    /*
     * Two slides. Slide 1: beat 0 hold [0, 1500), step into beat 1 [1500, 1800), hold [1800, 3300).
     * Slide change [3300, 3700), entrance of slide 2 [3700, 3900), slide 2 beat 0 hold [3900, 5400).
     */
    private val snapshot = DeckTimelineSnapshot(
        totalDurationMs = 5_400,
        slides = listOf(
            SlideSectionBar(0, "one", 0, 3_700, 0, 400, 2),
            SlideSectionBar(1, "two", 3_300, 5_400, 400, 0, 1),
        ),
        eventBeats = emptyList(),
        tracks = emptyList(),
        stateSpans = listOf(
            StateTimeSpan(0, 0, 0, 0, 1_500, isBoundary = false, isHold = true),
            StateTimeSpan(0, 0, 0, 1_500, 300, isBoundary = false),
            StateTimeSpan(1, 0, 1, 1_800, 1_500, isBoundary = false, isHold = true),
            StateTimeSpan(2, 0, 2, 3_300, 400, isBoundary = true),
            StateTimeSpan(3, 1, -1, 3_700, 200, isBoundary = true),
            StateTimeSpan(4, 1, 0, 3_900, 1_500, isBoundary = false, isHold = true),
        ),
    )
    private val timeline = CaptureTimeline(snapshot)

    @Test
    fun `slide beat and offset map to deck time`() {
        assertEquals(0, timeline.timeMsFor(0, 0))
        assertEquals(1_800, timeline.timeMsFor(0, 1))
        assertEquals(1_650, timeline.timeMsFor(0, 1, atMs = 150))
        // The transition into slide 2 covers the slide change and the entrance.
        assertEquals(600, timeline.transitionMs(1, 0))
        assertEquals(3_800, timeline.timeMsFor(1, 0, atMs = 500))
        // Offsets past the transition clamp to the beat at rest.
        assertEquals(3_900, timeline.timeMsFor(1, 0, atMs = 10_000))
        assertFailsWith<IllegalArgumentException> { timeline.timeMsFor(0, 2) }
    }

    @Test
    fun `deck time maps back to slide beat and offset`() {
        val rest = timeline.locate(500)
        assertEquals(0, rest.sceneIndex)
        assertEquals(0, rest.beat)
        assertFalse(rest.inTransition)
        assertNull(rest.atMs)

        val step = timeline.locate(1_650)
        assertEquals(1, step.beat)
        assertTrue(step.inTransition)
        assertEquals(150, step.atMs)
        assertEquals(300, step.transitionMs)

        val cross = timeline.locate(3_400)
        assertEquals(1, cross.sceneIndex)
        assertEquals(0, cross.beat)
        assertEquals(100, cross.atMs)
        assertEquals(600, cross.transitionMs)

        val end = timeline.locate(99_999)
        assertEquals(1, end.sceneIndex)
        assertFalse(end.inTransition)
        assertEquals(5_400, end.timeMs)
    }

    @Test
    fun `deck time maps to the same seek as the Studio playhead and to a loop clock`() {
        assertEquals(CaptureSeek(0, 0.5f), timeline.seekFor(1_650))
        assertEquals(CaptureSeek(1, 0f), timeline.seekFor(2_000))
        assertEquals(CaptureSeek(2, 0.25f), timeline.seekFor(3_400))
        assertEquals(500L, timeline.loopMsFor(3_800, sceneIndex = 1))
        assertEquals(1_650L, timeline.loopMsFor(1_650, sceneIndex = 0))
    }

    @Test
    fun `frame flags become a request with every position and loop time`() {
        val request = DeckAgentCliCapture.parseRequest(
            arrayOf(
                "--capture-frames", "--deck=foundation", "--slide=s12", "--beat=3",
                "--at-ms=0,240", "--time-ms=1000", "--loop-ms=0,500", "--size=640x360", "--out=/tmp/x",
            ),
        )
        assertEquals("foundation", request.deck)
        assertEquals(640, request.width)
        assertEquals(360, request.height)
        assertEquals("/tmp/x", request.outDir)
        assertEquals(
            listOf(
                FrameTarget(slide = "s12", beat = 3, atMs = 0, loopMs = 0),
                FrameTarget(slide = "s12", beat = 3, atMs = 0, loopMs = 500),
                FrameTarget(slide = "s12", beat = 3, atMs = 240, loopMs = 0),
                FrameTarget(slide = "s12", beat = 3, atMs = 240, loopMs = 500),
                FrameTarget(timeMs = 1_000, loopMs = 0),
                FrameTarget(timeMs = 1_000, loopMs = 500),
            ),
            request.frames,
        )
        assertTrue(request.videos.isEmpty())
    }

    @Test
    fun `video flags become one video target`() {
        val range = DeckAgentCliCapture.parseRequest(
            arrayOf("--capture-video", "--deck=d", "--from=s3:1", "--to=5", "--fps=24"),
        ).videos.single()
        assertEquals(SlideBeat("s3", 1), range.from)
        assertEquals(SlideBeat("5", 0), range.to)
        assertEquals(24, range.fps)

        val times = DeckAgentCliCapture.parseRequest(
            arrayOf("--capture-video", "--deck=d", "--from-ms=100", "--to-ms=900"),
        ).videos.single()
        assertEquals(100, times.fromMs)
        assertEquals(900, times.toMs)

        val loop = DeckAgentCliCapture.parseRequest(
            arrayOf("--capture-video", "--deck=d", "--slide=s2", "--beat=1", "--loop-duration-ms=3000"),
        ).videos.single()
        assertEquals(SlideBeat("s2", 1), loop.loopAt)
        assertEquals(3_000, loop.loopDurationMs)
    }

    @Test
    fun `bad capture flags are rejected with a message`() {
        fun rejects(vararg args: String) {
            assertFails { DeckAgentCliCapture.parseRequest(arrayOf(*args)) }
        }
        assertFailsWith<IllegalArgumentException> { DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--deck=d")) }
        assertFailsWith<IllegalArgumentException> {
            DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--deck=d", "--time-ms=1", "--beat=2"))
        }
        assertFailsWith<IllegalArgumentException> {
            DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--deck=d", "--slide=s1", "--fps=10"))
        }
        assertFailsWith<IllegalArgumentException> {
            DeckAgentCliCapture.parseRequest(arrayOf("--capture-video", "--deck=d", "--slide=s1", "--at-ms=10"))
        }
        assertFailsWith<IllegalArgumentException> {
            DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--capture-video", "--deck=d"))
        }
        assertFailsWith<IllegalArgumentException> {
            DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--deck=d", "--slide=s1", "--wat=1"))
        }
        rejects("--capture-frames", "--deck=d", "--slide=s1", "--at-ms=-5")
        rejects("--capture-video", "--deck=d", "--from=s1:x", "--to=s2")
    }

    @Test
    fun `request and result survive a JSON round trip`() {
        val request = CaptureRequest(
            deck = "foundation",
            frames = listOf(FrameTarget(slide = "beats", beat = 2, atMs = 175), FrameTarget(timeMs = 900, loopMs = 40)),
            videos = listOf(VideoTarget(from = SlideBeat("beats", 1), to = SlideBeat("shared-move")), VideoTarget(fromMs = 0, toMs = 10)),
            width = 320,
            height = 180,
        )
        assertEquals(request, CaptureJson.decodeRequest(CaptureJson.encodeRequest(request)))

        val moment = CaptureMoment(1, "beats", 2, "transition", 175, 500, 3_675, 3_675)
        val result = CaptureResult(
            deckId = "foundation", theme = "dark", width = 320, height = 180, outDir = "/o", manifest = "/o/capture.json",
            timelineDurationMs = 30_000,
            files = listOf(CaptureFile("png", "/o/a.png", moment), CaptureFile("mp4", "/o/b.mp4", moment, moment, 30, 2)),
        )
        assertEquals(result, CaptureJson.decodeResult(CaptureJson.encodeResult(result)))
    }

    @Test
    fun `a request file is read as JSON`() {
        val dir = Files.createTempDirectory("ciacola-capture-request-")
        try {
            val file = dir.resolve("request.json")
            Files.writeString(file, """{ "deck": "foundation", "frames": [ { "timeMs": 10 } ] }""", StandardCharsets.UTF_8)
            val request = DeckAgentCliCapture.parseRequest(arrayOf("--capture-request=$file"))
            assertEquals(CaptureRequest(deck = "foundation", frames = listOf(FrameTarget(timeMs = 10))), request)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a mistake in a request file is reported in plain words with its place`() {
        val dir = Files.createTempDirectory("ciacola-capture-request-")
        try {
            val file = dir.resolve("request.json")
            Files.writeString(file, "{\n  \"deck\": \"foundation\",\n  \"out\": \"secret-folder\"\n}")
            val message = assertFailsWith<IllegalArgumentException> {
                DeckAgentCliCapture.parseRequest(arrayOf("--capture-request=$file"))
            }.message.orEmpty()
            assertTrue("line 3" in message && "unknown key 'out'" in message && "$file" in message, message)
            for (part in listOf("ignoreUnknownKeys", "JSON input", "secret-folder")) assertFalse(part in message, message)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
