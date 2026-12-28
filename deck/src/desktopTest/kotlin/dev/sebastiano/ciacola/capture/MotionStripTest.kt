package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.decks.DeckAgentCliCapture
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class MotionStripTest {

    private val horizontal = StripLine(0.0, 200.0, 1_920.0, 200.0)

    /** A red box of 200 x 200 at 100,100. In beat 1, [axis] of its frame goes to [to] in one second, at a constant speed. */
    private fun movingBox(axis: String, to: Int): DeckDocument {
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject { putJsonObject("frame") { put(axis, to) } },
            durationMs = MOVE_MS,
            curve = Curve.Linear,
        )
        val box = NodeSpec(
            id = "box",
            frame = FrameSpec(100.0, 100.0, 200.0, 200.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
            builds = listOf(change),
        )
        val slide = SlideSpec(
            id = "move",
            title = "Move",
            background = Fill.Solid("#000000"),
            beats = List(2) { BeatSpec() },
            nodes = listOf(box),
        )
        return DeckDocument(id = "strip", title = "Strip", slides = listOf(slide))
    }

    /** Runs `capture-frames` with [flags] on [document], at a quarter of the stage so that pixels and stage units differ. */
    private fun <T> capture(
        document: DeckDocument,
        vararg flags: String,
        size: String = "480x270",
        inspect: (CaptureResult) -> T,
    ): T {
        val dir = Files.createTempDirectory("ciacola-strip-")
        try {
            val deck = dir.resolve("strip.deck.json")
            Files.writeString(deck, CanonicalJson.print(document))
            val request = DeckAgentCliCapture.parseRequest(
                arrayOf("--capture-frames", "--deck=$deck", "--dir=$dir", "--out=${dir.resolve("out")}", "--size=$size", *flags),
            )
            return inspect(CaptureService().capture(request))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun image(file: CaptureFile): BufferedImage = ImageIO.read(Path.of(file.path).toFile())

    private fun red(image: BufferedImage, x: Int, y: Int): Int = image.getRGB(x, y) shr 16 and 0xFF

    /** The middle of the red part of a row, from 0 at the left edge of the strip to 1 at its right edge. */
    private fun redMiddle(image: BufferedImage, row: Int): Double {
        var weight = 0.0
        var sum = 0.0
        for (column in 0 until image.width) {
            val red = red(image, column, row)
            weight += red
            sum += red * (column + 0.5)
        }
        assertTrue(weight > 0, "No box in row $row")
        return sum / weight / image.width
    }

    private fun row(image: BufferedImage, row: Int): List<Int> = List(image.width) { image.getRGB(it, row) }

    /** Checks the place of the box in every row of a strip of the whole transition. */
    private fun checkLinearMove(result: CaptureResult, columns: Int, stageLength: Double, travel: Double) {
        val file = result.files.single()
        val strip = assertNotNull(file.strip)
        val image = image(file)
        assertEquals(columns, strip.width)
        assertEquals(listOf(strip.width, strip.height), listOf(image.width, image.height))
        assertEquals(16, strip.stepMs)
        assertEquals("rest", file.start.phase)
        assertEquals("rest", file.end!!.phase)
        assertEquals(1, file.end.beat)

        // Ten rows of rest, the last moment before the move, and the move. After it, there is rest again.
        val moveStartMs = strip.firstMs + 161
        assertTrue(strip.lastMs - (moveStartMs + MOVE_MS) in 160..176, "The strip ends at ${strip.lastMs} ms")
        for (row in 0 until strip.height) {
            val timeMs = strip.firstMs + row * strip.stepMs
            val progress = ((timeMs - moveStartMs) / MOVE_MS.toDouble()).coerceIn(0.0, 1.0)
            // The box travels 11 stage units or more from one row to the next, so a row at the wrong time is found.
            assertEquals(200.0 + travel * progress, redMiddle(image, row) * stageLength, 4.0, "Middle of the box at $timeMs ms")
        }
    }

    @Test
    fun `a linear move draws a straight edge along a horizontal line`() {
        capture(movingBox("x", 1_100), "--slide=move", "--beat=1", "--sheet=transition", "--strip=0,200,1920,200") { result ->
            assertEquals("strip-01-move-b1-transition.png", Path.of(result.files.single().path).fileName.toString())
            checkLinearMove(result, columns = 480, stageLength = 1_920.0, travel = 1_000.0)
        }
    }

    @Test
    fun `a picture of another shape gives the same strip`() {
        val flags = arrayOf("--slide=move", "--beat=1", "--sheet=transition", "--strip=0,200,1920,200")
        capture(movingBox("x", 1_100), *flags, size = "480x480") { result ->
            checkLinearMove(result, columns = 480, stageLength = 1_920.0, travel = 1_000.0)
        }
    }

    @Test
    fun `a jump at the end of a transition shows for several rows on both sides`() {
        val moving = movingBox("x", 1_100)
        // The path ends 250 before the frame, so the box jumps when the move ends.
        val slides = moving.slides.map { slide ->
            slide.copy(nodes = slide.nodes.map { n -> n.copy(builds = n.builds.map { (it as Build.Change).copy(path = "M 0 0 L 750 0") }) })
        }
        capture(moving.copy(slides = slides), "--slide=move", "--beat=1", "--sheet=transition", "--strip=0,200,1920,200") { result ->
            val image = image(result.files.single())
            val places = List(image.height) { redMiddle(image, it) * 1_920 }
            val jump = places.zipWithNext().indexOfFirst { (before, after) -> after - before > 100 }
            assertTrue(jump > 0 && places.size - 1 - jump >= 8, "Jump after row $jump of ${places.size}")
            assertEquals(950.0, places[jump], 20.0)
            for (row in jump + 1 until places.size) assertEquals(1_200.0, places[row], 4.0, "Row $row")
        }
    }

    @Test
    fun `a vertical line reads from its first point to its second`() {
        val document = movingBox("y", 800)
        capture(document, "--slide=move", "--beat=1", "--sheet=transition", "--strip=200,0,200,1080") { result ->
            checkLinearMove(result, columns = 270, stageLength = 1_080.0, travel = 700.0)
        }
        // From the bottom to the top, the box starts near the right edge.
        capture(document, "--slide=move", "--beat=1", "--sheet=transition", "--strip=200,1080,200,0") { result ->
            val image = image(result.files.single())
            assertEquals(1 - 200.0 / 1_080, redMiddle(image, 0), 0.01)
            assertEquals(1 - 900.0 / 1_080, redMiddle(image, image.height - 1), 0.01)
        }
    }

    @Test
    fun `rows change while the box moves and are identical while the beat is held`() {
        capture(movingBox("x", 1_100), "--slide=move", "--beat=1", "--sheet=beat", "--strip=0,200,1920,200") { result ->
            val file = result.files.single()
            val strip = file.strip!!
            val image = image(file)
            // The beat starts with its move, and its last row is still in it.
            val firstRestRow = (0 until strip.height).first { strip.firstMs + it * strip.stepMs >= strip.firstMs + MOVE_MS }
            assertTrue(strip.height - firstRestRow > 50, "The strip has the rest of the beat: ${strip.height} rows")
            for (row in 1 until firstRestRow) assertFalse(row(image, row) == row(image, row - 1), "Row $row did not change")
            val rest = row(image, firstRestRow)
            assertTrue(rest.toSet().size > 1, "The held rows show the box")
            for (row in firstRestRow until strip.height) assertEquals(rest, row(image, row), "Row $row changed")
        }
    }

    @Test
    fun `the time and the place in the JSON lead back to the frame`() {
        val document = movingBox("x", 1_100)
        val rows = listOf(17, 38, 55)
        // A slanted line across the whole way of the box.
        val (strip, stripRows) = capture(
            document, "--slide=move", "--beat=1", "--sheet=transition", "--step-ms=20", "--strip=0,110,1920,290",
        ) { result ->
            assertEquals(result, CaptureJson.decodeResult(CaptureJson.encodeResult(result)))
            val file = result.files.single()
            val info = assertNotNull(file.strip)
            assertEquals(20, info.stepMs)
            assertEquals(file.start.timeMs, info.firstMs)
            assertEquals(file.end!!.timeMs, info.lastMs)
            assertEquals(info.lastMs, info.firstMs + (info.height - 1) * info.stepMs)
            val image = image(file)
            info to rows.map { row(image, it) }
        }
        val times = rows.map { strip.firstMs + it * strip.stepMs }
        capture(document, "--time-ms=${times.joinToString(",")}") { result ->
            result.files.forEachIndexed { i, file ->
                assertEquals(times[i], file.start.timeMs)
                val frame = image(file)
                var different = 0
                for (column in 0 until strip.width) {
                    val way = (column + 0.5) / strip.width
                    val x = strip.line.x1 + (strip.line.x2 - strip.line.x1) * way
                    val y = strip.line.y1 + (strip.line.y2 - strip.line.y1) * way
                    val inFrame = red(frame, (x / 4).toInt(), (y / 4).toInt())
                    if (abs(inFrame - (stripRows[i][column] shr 16 and 0xFF)) > 8) different++
                }
                // Only the two edges of the box may differ, because the strip mixes pixels. One wrong row moves each by 5 pixels.
                assertTrue(different <= 4, "Row ${rows[i]} differs from the frame at ${times[i]} ms in $different columns")
                assertTrue(stripRows[i].any { it shr 16 and 0xFF > 200 }, "Row ${rows[i]} does not show the box")
            }
        }
    }

    /** RGBA bytes with the column in red and the row in green. */
    private fun coordinates(width: Int, height: Int) = ByteArray(width * height * 4) { i ->
        val pixel = i / 4
        when (i % 4) {
            0 -> pixel % width
            1 -> pixel / width
            2 -> 0
            else -> 255
        }.toByte()
    }

    /** The `(column, row)` that each sample of [line] reads from a picture of 200 x 200 of a stage of 1000 x 500. */
    private fun places(line: StripLine): List<Pair<Int, Int>> {
        // The stage takes rows 50 to 149 of the picture, one pixel for five units.
        val sampler = StripSampler(line, StageSize(1_000, 500), 200, 200)
        val target = ByteArray(sampler.columns * 4 + 4)
        sampler.sample(coordinates(200, 200), target, 4)
        assertEquals(List(4) { 0.toByte() }, target.take(4), "Writes only at its offset")
        return List(sampler.columns) { (target[4 + it * 4].toInt() and 0xFF) to (target[5 + it * 4].toInt() and 0xFF) }
    }

    @Test
    fun `a line is sampled once per pixel where the picture shows the stage`() {
        assertEquals(List(200) { it to 100 }, places(StripLine(0.0, 252.5, 1_000.0, 252.5)))
        assertEquals(List(100) { 100 to 50 + it }, places(StripLine(502.5, 0.0, 502.5, 500.0)))
        assertEquals(List(100) { 100 to 149 - it }, places(StripLine(502.5, 500.0, 502.5, 0.0)))
        // On the edge of the stage, no sample takes in the bar next to it.
        assertEquals(List(200) { it to 50 }, places(StripLine(0.0, 0.0, 1_000.0, 0.0)))
        assertEquals(List(200) { it to 149 }, places(StripLine(0.0, 500.0, 1_000.0, 500.0)))

        val slanted = places(StripLine(0.0, 0.0, 500.0, 500.0))
        assertEquals(141, slanted.size)
        slanted.forEachIndexed { i, (column, row) ->
            val way = (i + 0.5) / 141 * 100 - 0.5
            assertEquals(way.coerceAtLeast(0.0), column.toDouble(), 0.51, "Column of sample $i")
            assertEquals(way.coerceAtLeast(0.0) + 50, row.toDouble(), 0.51, "Row of sample $i")
        }
    }

    @Test
    fun `a sample between two pixels mixes them`() {
        // Two pixels, black and white, on a stage of the same size.
        val picture = byteArrayOf(0, 0, 0, -1, -1, -1, -1, -1)
        val sampler = StripSampler(StripLine(0.5, 0.5, 1.5, 0.5), StageSize(2, 1), 2, 1)
        val target = ByteArray(4)
        assertEquals(1, sampler.columns)
        sampler.sample(picture, target, 0)
        assertEquals(128, target[0].toInt() and 0xFF)
        assertEquals(255, target[3].toInt() and 0xFF)
    }

    @Test
    fun `the times of the rows keep one step`() {
        fun around(momentMs: Int, spanMs: Int?, stepMs: Int) = StripTimes.around(momentMs, spanMs, stepMs, totalMs = 5_400).toList()
        assertEquals(listOf(1_970, 1_980, 1_990, 2_000, 2_010, 2_020, 2_030), around(2_000, 70, 10))
        // The deck ends before the span does.
        assertEquals(listOf(5, 15, 25), around(5, 40, 10))
        assertEquals(listOf(5_375, 5_385, 5_395), around(5_395, 40, 10))
        val default = around(2_000, null, 16)
        assertEquals(1_504, default.first())
        assertEquals(2_496, default.last())
        assertTrue(2_000 in default)
        assertFailsWith<IllegalArgumentException> { around(5_401, null, 16) }

        assertEquals(listOf(100, 116, 132), StripTimes.within(100..147, 16).toList())

        // 160 ms of rest on both sides.
        assertEquals((840..1_310 step 10).toList(), StripTimes.transition(1_000..1_147, 10, 5_400).toList())
        // The deck has less rest than that.
        assertEquals((8..198 step 10).toList(), StripTimes.transition(38..100, 10, 200).toList())
        // A step longer than the rest still reaches the end of the transition.
        assertEquals(listOf(1_000, 1_200, 1_400), StripTimes.transition(1_000..1_300, 200, 5_400).toList())
    }

    @Test
    fun `strip flags become one strip`() {
        fun parse(vararg flags: String) = DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--deck=d", *flags))
        val around = parse("--strip=0,200,1920,200", "--around=3600", "--span-ms=800", "--step-ms=8")
        assertEquals(listOf(StripTarget(horizontal, aroundMs = 3_600, spanMs = 800, stepMs = 8)), around.strips)
        assertTrue(around.sheets.isEmpty() && around.frames.isEmpty())
        assertEquals(around, CaptureJson.decodeRequest(CaptureJson.encodeRequest(around)))
        assertEquals(
            listOf(StripTarget(StripLine(0.5, 1.0, 2.0, 3.0), slide = "s", beat = 2, part = SheetPart.Transition, stepMs = 16)),
            parse("--strip=0.5, 1, 2, 3", "--slide=s", "--beat=2", "--sheet=transition").strips,
        )
        assertTrue(parse("--around=5").strips.isEmpty())
    }

    @Test
    fun `bad strip options are rejected with a message`() {
        fun rejects(expected: String, vararg flags: String) {
            val error = assertFails { DeckAgentCliCapture.parseRequest(arrayOf("--deck=d", *flags)) }
            assertTrue(expected in error.message.orEmpty(), "${flags.toList()}: ${error.message}")
        }
        val frames = "--capture-frames"
        val strip = "--strip=0,5,9,5"
        for (bad in listOf("", "1,2,3", "1,2,3,x", "1,2,3,4,5", "1,2,3,4,x", "1,2,3,NaN")) {
            rejects("Invalid --strip value '$bad'", frames, "--strip=$bad", "--around=5")
        }
        rejects("two different points", frames, "--strip=4,4,4,4", "--around=5")
        rejects("--strip needs --around", frames, strip)
        rejects("--strip needs --around", frames, strip, "--slide=1")
        rejects("--step-ms needs --strip", frames, "--around=5", "--step-ms=5")
        rejects("1 to 1000 ms, got 0", frames, strip, "--around=5", "--step-ms=0")
        rejects("1 to 1000 ms, got 1001", frames, strip, "--around=5", "--step-ms=1001")
        rejects("span of a motion strip must be 1 ms or more", frames, strip, "--around=5", "--span-ms=0")
        rejects("--tiles does not work with --strip", frames, strip, "--around=5", "--tiles=4")
        rejects("--tile-width does not work with --strip", frames, strip, "--around=5", "--tile-width=320")
        rejects("--pick does not work with", frames, strip, "--around=5", "--pick=1,1")
        rejects("--strip does not work with --loop-seams", frames, strip, "--loop-seams")
        rejects("--strip only works with --capture-frames", "--capture-video", "--from=1", "--to=2", strip)
    }

    @Test
    fun `a strip that does not fit the stage or the limits is an error and not a cut`() {
        val document = movingBox("x", 1_100)
        fun rejects(expected: String, vararg flags: String) {
            val error = assertFailsWith<CaptureException> { capture(document, *flags) { } }
            assertTrue(expected in error.message.orEmpty(), "${flags.toList()}: ${error.message}")
        }
        rejects("goes outside the stage (1920x1080)", "--strip=0,540,1921,540", "--around=5")
        rejects("goes outside the stage (1920x1080)", "--strip=0,-1,1920,540", "--around=5")
        rejects("past the end of the deck", "--strip=0,540,1920,540", "--around=99999")
        rejects("only one frame", "--strip=0,540,1920,540", "--around=500", "--span-ms=10")
        // The move and the beat at rest take 2.5 seconds.
        rejects("at most 2000 frames", "--strip=0,540,1920,540", "--slide=move", "--beat=1", "--sheet=beat", "--step-ms=1")
        // The first beat takes 1.5 seconds.
        rejects("too large (12000x1500 pixels)", "--strip=0,540,1920,540", "--slide=move", "--sheet=beat", "--step-ms=1", "--size=12000x6750")
        // A request file gets the same checks.
        assertFailsWith<CaptureException> {
            CaptureService().capture(CaptureRequest(deck = "d", strips = listOf(StripTarget(horizontal, aroundMs = 1, stepMs = 0))))
        }
    }

    @Test
    fun `other files have no strip`() {
        val file = CaptureFile("png", "/o/a.png", CaptureMoment(1, "a", 0, "rest", null, 0, 0, 0))
        assertNull(file.strip)
        assertFalse("strip" in CaptureJson.encodeResult(CaptureResult("d", "dark", 320, 180, "/o", "/o/capture.json", 1_500, listOf(file))))
    }

    private companion object {
        const val MOVE_MS = 1_000
    }
}
