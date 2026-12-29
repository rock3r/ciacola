package dev.sebastiano.ciacola.capture

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.decks.DeckAgentCli
import dev.sebastiano.ciacola.decks.DeckAgentCliCapture
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.LoopStartAnchor
import dev.sebastiano.ciacola.document.LoopStartSpec
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.timeline.DocumentTimelinePlannerCache
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoopSeamCheckTest {

    /** Moves to the right by twice the height of the element, and does not come back. */
    private val oneWay = Build.Emphasis(
        beat = 0,
        effect = "pulse",
        channels = mapOf("offsetX" to MotionChannelSpec(from = 0.0, to = 2.0)),
        durationMs = 1_000,
        curve = Curve.Linear,
        repeat = BuildRepeat.Loop,
    )
    private val pulse = oneWay.copy(channels = emptyMap())

    private fun box(id: String, build: Build, y: Double = 200.0) = NodeSpec(
        id = id,
        frame = FrameSpec(200.0, y, 200.0, 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        builds = listOf(build),
    )

    private fun slide(id: String, vararg nodes: NodeSpec, beats: Int = 1) =
        SlideSpec(id = id, background = Fill.Solid("#000000"), beats = List(beats) { BeatSpec() }, nodes = nodes.toList())

    private fun <T> withDeck(document: DeckDocument, block: (dir: Path, deck: String) -> T): T {
        val dir = Files.createTempDirectory("ciacola-loops-")
        try {
            val deck = dir.resolve("loops.deck.json")
            Files.writeString(deck, CanonicalJson.print(document))
            return block(dir, deck.toString())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun check(
        vararg slides: SlideSpec,
        target: LoopSeamTarget = LoopSeamTarget(),
        height: Int = 360,
        inspect: (CaptureResult) -> Unit = {},
    ): LoopSeamReport = withDeck(DeckDocument(id = "loops", slides = slides.toList())) { dir, deck ->
        val result = CaptureService().capture(
            CaptureRequest(
                deck = deck, decksDir = dir.toString(), width = 640, height = height, outDir = dir.resolve("out").toString(), loopSeams = target,
            ),
        )
        inspect(result)
        assertNotNull(result.loopSeams)
    }

    @Test
    fun `a looping build that does not come back is reported with its place and frames`() {
        val report = check(slide("empty"), slide("one", box("mover", oneWay.copy(beat = 1)), beats = 2)) { result ->
            val jump = result.loopSeams!!.jumps.single()
            for (path in listOf(jump.endFrame, jump.startFrame)) assertTrue(Files.isRegularFile(Path.of(path)), path)
            assertEquals(result, CaptureJson.decodeResult(CaptureJson.encodeResult(result)))
        }
        assertEquals(1, report.checked)
        val jump = report.jumps.single()
        assertEquals(2, jump.slideNumber)
        assertEquals("one", jump.slideId)
        assertEquals(1, jump.beat)
        assertEquals("build", jump.kind)
        assertEquals(listOf("mover"), jump.elements)
        assertEquals("pulse", jump.effect)
        assertNull(jump.loopId)
        assertEquals(1_000L, jump.periodMs)
        assertEquals(200.0, jump.place.x, 40.0)
        assertEquals(200.0, jump.place.y, 40.0)
        assertEquals(200.0, jump.place.h, 60.0)
        assertTrue(jump.place.w > 400.0, "Covers both places of the element: ${jump.place}")
        assertTrue(jump.strengthPercent > 50.0, "$jump")
    }

    @Test
    fun `a jump keeps its place on the slide in a picture of another shape`() {
        val place = check(slide("one", box("mover", oneWay)), height = 640).jumps.single().place
        assertEquals(200.0, place.x, 40.0)
        assertEquals(200.0, place.y, 40.0)
        assertEquals(200.0, place.h, 60.0)
    }

    @Test
    fun `a looping build that ends where it starts is quiet`() {
        val report = check(slide("one", box("pulse", pulse)))
        assertEquals(1, report.checked)
        assertEquals(emptyList(), report.jumps)
    }

    @Test
    fun `a jump of a looping build with fps is found and its steps are not reported`() {
        val report = check(slide("one", box("pulse", pulse.copy(fps = 4)), box("mover", oneWay.copy(fps = 4), y = 600.0)))
        assertEquals(2, report.checked)
        assertEquals(listOf("mover"), report.jumps.single().elements)
    }

    @Test
    fun `builds that reverse or restart on purpose are not checked`() {
        val report = check(
            slide("one", box("back", oneWay.copy(autoReverse = true)), box("thrice", oneWay.copy(repeat = BuildRepeat.Count(3)), y = 600.0)),
        )
        assertEquals(LoopSeamReport(checked = 0, jumps = emptyList()), report)
    }

    @Test
    fun `of two loops that restart together only the one that jumps is reported`() {
        val report = check(slide("one", box("pulse", pulse), box("mover", oneWay, y = 600.0)))
        assertEquals(2, report.checked)
        assertEquals(listOf("mover"), report.jumps.single().elements)
        assertEquals(600.0, report.jumps.single().place.y, 40.0)
    }

    @Test
    fun `one slide can be checked alone`() {
        val slides = arrayOf(slide("a", box("first", oneWay)), slide("b", box("second", oneWay)))
        assertEquals(listOf("a", "b"), check(*slides).jumps.map { it.slideId })
        val one = check(*slides, target = LoopSeamTarget(slide = "2"))
        assertEquals(1, one.checked)
        assertEquals("b", one.jumps.single().slideId)
        val error = assertFailsWith<CaptureException> { check(*slides, target = LoopSeamTarget(slide = "nope")) }
        assertTrue("Unknown slide 'nope'" in error.message.orEmpty(), error.message)
    }

    /** `test.wave` swings once a second whatever its period, so another period cuts a swing short. */
    private val specimens = deckSpecimens {
        specimen("test.wave") {
            val time = loop("time", periodMs = 1_000L)
            content {
                val shift = sin(2 * PI * time() / 1_000.0).toFloat()
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(Color.White, topLeft = Offset(size.width * (0.4f + 0.3f * shift), 0f), size = Size(size.width * 0.2f, size.height))
                }
            }
        }
    }

    private fun checkWave(periodMs: Long, config: LoopConfigSpec? = null): LoopSeamReport {
        val wave = NodeSpec(id = "wave", frame = FrameSpec(400.0, 400.0, 1_000.0, 200.0), specimen = SpecimenPayload(ref = "test.wave"))
        val loopId = "test.wave/time"
        val document = DeckDocument(
            id = "loops",
            slides = listOf(slide("one", wave, beats = 2)),
            loopPeriodsMs = mapOf(loopId to periodMs),
            loopConfigs = listOfNotNull(config?.let { loopId to it }).toMap(),
        )
        // The file has no specimen, because only the built-in ones can be loaded from it.
        return withDeck(DeckDocument(id = "loops", slides = listOf(slide("one")))) { dir, deck ->
            val resolved = DeckAgentCli.resolveAndDecodeDeck(deck, dir.toString())
            val themeName = DocumentThemeResolver.resolveActiveThemeName(document)
            val planned = DocumentTimelinePlannerCache().buildSnapshot(document = document, themeName = themeName, specimens = specimens)
            val timeline = CaptureTimeline(planned.snapshot)
            LoopSeamCheck(
                document = document,
                slides = document.slides,
                planned = planned,
                timeline = timeline,
                planner = CapturePlanner(document, document.slides, timeline),
                width = 640,
                height = 360,
                storyboard = { shown, stage, loopOriginMs ->
                    DeckAgentCli.buildHeadlessStoryboard(
                        entry = resolved.entry.copy(specimens = specimens),
                        source = resolved.source,
                        document = shown,
                        themeName = themeName,
                        forVideo = true,
                        decksDir = resolved.decksDir,
                        loopOriginMillis = { id, _ -> stage.frame?.let { loopOriginMs(id, it) } },
                    )
                },
            ).run(LoopSeamTarget(), dir)
        }
    }

    @Test
    fun `a specimen loop jumps when its period cuts its motion short`() {
        assertEquals(LoopSeamReport(checked = 1, jumps = emptyList()), checkWave(periodMs = 1_000L))

        val jump = checkWave(periodMs = 1_250L).jumps.single()
        assertEquals("specimen", jump.kind)
        assertEquals("test.wave/time", jump.loopId)
        assertEquals(listOf("wave"), jump.elements)
        assertEquals(0, jump.beat)
        assertEquals(1_250L, jump.periodMs)
        assertNull(jump.effect)
    }

    @Test
    fun `a specimen loop is checked on the beat where it starts and not when its rounds are limited`() {
        val late = LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1, delayMs = 300L))
        assertEquals(1, checkWave(periodMs = 1_250L, config = late).jumps.single().beat)
        assertEquals(0, checkWave(periodMs = 1_250L, config = LoopConfigSpec(iterations = 3)).checked)
    }

    @Test
    fun `the option is read and does not mix with a moment`() {
        fun parse(vararg flags: String) = DeckAgentCliCapture.parseRequest(arrayOf("--deck=d", *flags))
        val request = parse("--capture-frames", "--loop-seams", "--slide=3")
        assertEquals(LoopSeamTarget(slide = "3"), request.loopSeams)
        assertTrue(request.frames.isEmpty())
        assertEquals(request, CaptureJson.decodeRequest(CaptureJson.encodeRequest(request)))
        assertEquals(LoopSeamTarget(), parse("--capture-frames", "--loop-seams").loopSeams)
        assertNull(parse("--capture-frames", "--slide=3").loopSeams)
        for (flag in listOf("--beat=1", "--at-ms=5", "--loop-ms=5", "--pick=1,1", "--around=5", "--tiles=4")) {
            val error = assertFails { parse("--capture-frames", "--loop-seams", flag) }
            assertTrue("does not work with --loop-seams" in error.message.orEmpty(), "$flag: ${error.message}")
        }
        assertFails { parse("--capture-video", "--loop-seams", "--from=1", "--to=2") }
    }

    private fun hashes(node: NodeSpec, vararg frames: FrameTarget, beats: Int = 1): List<String?> =
        withDeck(DeckDocument(id = "loops", slides = listOf(slide("one", node, beats = beats)))) { dir, deck ->
            CaptureService().capture(
                CaptureRequest(deck, dir.toString(), frames.toList(), width = 320, height = 180, outDir = dir.resolve("out").toString()),
            ).files.map { it.pixelHash }
        }

    @Test
    fun `the hash of a frame is the same for the same moment and changes with the picture`() {
        val rest = FrameTarget(slide = "one")
        val later = rest.copy(loopMs = 5_300L)
        val still = box("box", pulse)
        val first = hashes(still, rest, later, rest)
        val restHash = assertNotNull(first[0])
        assertTrue(Regex("[0-9a-f]{64}").matches(restHash), restHash)
        assertEquals(restHash, first[2], "The same moment in one capture")
        assertFalse(first[1] == restHash, "Another moment of the loop")
        assertEquals(first, hashes(still, rest, later, rest), "The same moments in another capture")

        val moved = still.copy(frame = still.frame!!.copy(x = 210.0))
        assertFalse(hashes(moved, rest).single() == restHash, "A moved element")
    }

    /** The loop times that `--loop-ms=0,20000` asks for. The beat comes to rest between the two. */
    @Test
    fun `a looping build shows the same moment whatever loop time was captured before it`() {
        // The hold before the beat is not a whole number of 777 ms rounds, so a wrong start shows.
        val mover = box("mover", oneWay.copy(beat = 1, durationMs = 777))
        val early = FrameTarget(slide = "one", beat = 1, loopMs = 0L)
        val late = early.copy(loopMs = 20_000L)
        val alone = hashes(mover, late, beats = 2).single()
        val (first, second) = hashes(mover, early, late, beats = 2)
        assertFalse(first == second, "Two moments of the loop")
        assertEquals(alone, second, "The capture at 0 ms changed the one at 20000 ms")
    }
}
