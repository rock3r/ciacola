package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.decks.DeckAgentCliCapture
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.SlideSectionBar
import dev.sebastiano.ciacola.timeline.StateTimeSpan
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContactSheetTest {

    /*
     * Two slides. Slide 1: beat 0 hold [0, 1500), step into beat 1 [1500, 1800), hold [1800, 3300).
     * Slide change [3300, 3700), entrance of slide 2 [3700, 3900), slide 2 beat 0 hold [3900, 5400).
     */
    private val timeline = CaptureTimeline(
        DeckTimelineSnapshot(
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
        ),
    )
    private val slides = listOf(SlideSpec(id = "one"), SlideSpec(id = "two"))
    private val planner = CapturePlanner(DeckDocument(id = "sheets", slides = slides), slides, timeline)

    private fun plan(target: SheetTarget): PlannedSheet =
        planner.plan(CaptureRequest(deck = "sheets", sheets = listOf(target))).sheets.single()

    private fun around(momentMs: Int, spanMs: Int? = null, tiles: Int = 12) =
        SheetTimes.around(momentMs, spanMs, tiles, timeline.totalDurationMs)

    @Test
    fun `tiles fill rows and the last row may be short`() {
        val layout = SheetLayout(tileCount = 7, tileWidth = 320, frameWidth = 1_280, frameHeight = 720)
        assertEquals(3, layout.columns)
        assertEquals(3, layout.rows)
        assertEquals(180, layout.tileHeight)
        assertEquals(26, layout.labelHeight)
        // Gaps of 8 pixels around every tile, and a label strip under it.
        assertEquals(3 * 328L + 8, layout.width)
        assertEquals(3 * 214L + 8, layout.height)
        assertEquals(listOf(8, 8, 320, 180), layout.rect(0))
        assertEquals(listOf(664, 8, 320, 180), layout.rect(2))
        assertEquals(listOf(8, 222, 320, 180), layout.rect(3))
        assertEquals(listOf(8, 436, 320, 180), layout.rect(6))
    }

    @Test
    fun `times around a moment stay on the deck and never repeat`() {
        assertEquals(listOf(1_500, 1_750, 2_000, 2_250, 2_500), around(2_000, tiles = 5))
        assertEquals(listOf(1_900, 2_000, 2_100), around(2_000, spanMs = 200, tiles = 3))
        for (moment in listOf(0, 100, 2_345, 5_399, 5_400)) {
            for (tiles in listOf(2, 5, 12, 64)) {
                val times = around(moment, tiles = tiles)
                assertEquals(tiles, times.size, "$moment ms, $tiles tiles")
                assertTrue(moment in times, "No tile shows $moment ms: $times")
                assertTrue(times.all { it in 0..5_400 }, "Outside the deck: $times")
                assertTrue(times.zipWithNext().all { (a, b) -> a < b }, "Not in order: $times")
            }
        }
        // Near an edge of the deck, the sheet still starts and ends with its range.
        assertEquals(listOf(0, 100, 600), around(100, tiles = 3))
        assertEquals(listOf(4_800, 5_300, 5_400), around(5_300, tiles = 3))
        // A span shorter than the tile count gives one tile per millisecond.
        assertEquals(listOf(0, 1, 2), around(0, spanMs = 4))
        assertEquals(listOf(700, 701), around(700, spanMs = 1))
        assertFailsWith<IllegalArgumentException> { around(5_401) }
    }

    @Test
    fun `a beat sheet goes from its first frame to its last`() {
        val step = plan(SheetTarget(slide = "one", beat = 1, tiles = 5))
        assertEquals("sheet-01-one-b1.png", step.fileName)
        assertEquals(1_500, step.frames.first().moment.timeMs)
        assertEquals(3_299, step.frames.last().moment.timeMs)
        assertTrue(step.frames.all { it.moment.slideId == "one" && it.moment.beat == 1 })

        val first = plan(SheetTarget(slide = "one", tiles = 3)).frames.map { it.moment.timeMs }
        assertEquals(listOf(0, 749, 1_499), first)
        // The last beat ends with the deck.
        assertEquals(5_400, plan(SheetTarget(slide = "two")).frames.last().moment.timeMs)
    }

    @Test
    fun `a transition sheet goes from the old slide at rest to the new one at rest`() {
        val sheet = plan(SheetTarget(slide = "2", part = SheetPart.Transition, tiles = 4))
        assertEquals("sheet-01-two-b0-transition.png", sheet.fileName)
        val moments = sheet.frames.map { it.moment }
        assertEquals(listOf(3_299, 3_499, 3_699, 3_900), moments.map { it.timeMs })
        assertEquals("one", moments.first().slideId)
        assertEquals("rest", moments.first().phase)
        assertEquals("two", moments.last().slideId)
        assertEquals("rest", moments.last().phase)
        assertTrue(moments.drop(1).dropLast(1).all { it.phase == "transition" && it.slideId == "two" })

        assertFailsWith<IllegalArgumentException> { plan(SheetTarget(slide = "one", part = SheetPart.Transition)) }
    }

    @Test
    fun `a label holds the time, the beat and the slide`() {
        val moments = plan(SheetTarget(slide = "two", part = SheetPart.Transition, tiles = 3)).frames.map { it.moment }
        assertEquals("3299 ms · beat 1 · one", sheetLabel(moments[0]))
        assertEquals("3599 ms · into beat 0 · two", sheetLabel(moments[1]))
        assertEquals("3900 ms · beat 0 · two", sheetLabel(moments[2]))
    }

    @Test
    fun `sheet flags become one sheet`() {
        fun parse(vararg flags: String) =
            DeckAgentCliCapture.parseRequest(arrayOf("--capture-frames", "--deck=d", *flags))

        val around = parse("--around=3600", "--span-ms=800", "--tiles=9", "--tile-width=400")
        assertEquals(listOf(SheetTarget(aroundMs = 3_600, spanMs = 800, tiles = 9, tileWidth = 400)), around.sheets)
        assertTrue(around.frames.isEmpty())
        assertEquals(
            listOf(SheetTarget(slide = "beats", beat = 2, part = SheetPart.Transition)),
            parse("--slide=beats", "--beat=2", "--sheet=transition").sheets,
        )
        assertEquals(listOf(SheetTarget(slide = "3", part = SheetPart.Beat)), parse("--slide=3", "--sheet=beat").sheets)
        // Separate frames ask for no sheet.
        assertTrue(parse("--slide=beats").sheets.isEmpty())
        assertEquals(around, CaptureJson.decodeRequest(CaptureJson.encodeRequest(around)))
    }

    @Test
    fun `bad sheet options are rejected with a message`() {
        fun rejects(expected: String, vararg flags: String) {
            val error = assertFails { DeckAgentCliCapture.parseRequest(arrayOf("--deck=d", *flags)) }
            assertTrue(expected in error.message.orEmpty(), "${flags.toList()}: ${error.message}")
        }
        val frames = "--capture-frames"
        rejects("--around must be 0 or more", frames, "--around=-1")
        rejects("Invalid --around", frames, "--around=soon")
        rejects("span of a contact sheet must be 1 ms or more", frames, "--around=5", "--span-ms=0")
        rejects("2 to 64 tiles, got 1", frames, "--around=5", "--tiles=1")
        rejects("2 to 64 tiles, got 65", frames, "--around=5", "--tiles=65")
        rejects("240 to 1280 pixels wide, got 10", frames, "--around=5", "--tile-width=10")
        rejects("240 to 1280 pixels wide, got 5000", frames, "--around=5", "--tile-width=5000")
        rejects("too large", frames, "--around=5", "--tiles=64", "--tile-width=1280", "--size=1280x720")
        rejects("too large", frames, "--around=5", "--size=1x2000000000")
        rejects("not both", frames, "--around=5", "--sheet=beat", "--slide=1")
        rejects("takes no --slide or --beat", frames, "--around=5", "--slide=1")
        rejects("--sheet needs --slide", frames, "--sheet=beat")
        rejects("Invalid --sheet value 'all'", frames, "--sheet=all", "--slide=1")
        rejects("--span-ms only works with --around", frames, "--sheet=beat", "--slide=1", "--span-ms=10")
        rejects("--tiles needs --around or --sheet", frames, "--slide=1", "--tiles=4")
        rejects("--at-ms does not work with", frames, "--slide=1", "--sheet=beat", "--at-ms=5")
        rejects("--fps only works with --capture-video", frames, "--around=5", "--fps=30")
        rejects("--around only works with --capture-frames", "--capture-video", "--around=5")
        // A request file gets the same checks before the deck is loaded.
        assertFailsWith<CaptureException> {
            CaptureService().capture(CaptureRequest(deck = "d", sheets = listOf(SheetTarget(aroundMs = 1, tiles = 1_000))))
        }
    }

    @Test
    fun `the command writes one sheet and prints where its tiles are`() {
        val dir = Files.createTempDirectory("ciacola-contact-sheet-")
        try {
            val dissolve = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400)
            val deck = dir.resolve("sheet.deck.json")
            Files.writeString(
                deck,
                CanonicalJson.print(
                    DeckDocument(
                        id = "sheet",
                        title = "Sheet",
                        slides = listOf(
                            SlideSpec(id = "dark", title = "Dark", background = Fill.Solid("#000000"), transition = dissolve),
                            SlideSpec(id = "light", title = "Light", background = Fill.Solid("#FFFFFF"), transition = dissolve),
                        ),
                    ),
                ),
            )
            val out = dir.resolve("out")
            val json = runCli(
                "capture-frames", "--deck=$deck", "--dir=$dir", "--slide=light", "--sheet=transition",
                "--tiles=5", "--tile-width=240", "--size=320x180", "--out=$out",
            )

            val file = CaptureJson.decodeResult(json).files.single()
            assertEquals("png", file.kind)
            assertEquals(listOf("capture.json", "sheet-01-light-b0-transition.png"), out.toFile().list()!!.sorted())
            val sheet = assertNotNull(file.sheet)
            assertEquals(5, sheet.tiles.size)
            assertEquals(3, sheet.columns)
            assertEquals(2, sheet.rows)
            assertEquals(file.start, sheet.tiles.first().moment)
            assertEquals(file.end, sheet.tiles.last().moment)
            assertEquals("dark", file.start.slideId)
            assertEquals("light", sheet.tiles.last().moment.slideId)
            assertEquals("rest", sheet.tiles.last().moment.phase)

            val image = ImageIO.read(Path.of(file.path).toFile())
            assertEquals(sheet.width, image.width)
            assertEquals(sheet.height, image.height)
            assertEquals(3 * 248 + 8, image.width)
            assertEquals(2 * (135 + 26 + 8) + 8, image.height)
            for ((rect) in sheet.tiles) {
                val (x, y, w, h) = rect
                assertEquals(listOf(240, 135), listOf(w, h))
                assertTrue(x >= 0 && y >= 0 && x + w <= image.width && y + h <= image.height, "$rect is outside the sheet")
                assertTrue(hasLabel(image, x, y + h, w), "No label under $rect")
            }
            assertTrue(centerRed(image, sheet.tiles.first()) < 40, "The first tile does not show the old slide")
            assertTrue(centerRed(image, sheet.tiles.last()) > 215, "The last tile does not show the new slide")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `separate frames keep their output`() {
        val moment = CaptureMoment(1, "beats", 0, "rest", null, 0, 0, 0)
        val file = CaptureFile("png", "/o/a.png", moment)
        assertNull(file.sheet)
        val result = CaptureResult("d", "dark", 320, 180, "/o", "/o/capture.json", 1_500, listOf(file))
        assertFalse("sheet" in CaptureJson.encodeResult(result))
    }

    private fun centerRed(image: BufferedImage, tile: SheetTile): Int {
        val (x, y, w, h) = tile.rect
        return image.getRGB(x + w / 2, y + h / 2) shr 16 and 0xFF
    }

    /** Whether the strip under a tile has light text on the dark sheet. */
    private fun hasLabel(image: BufferedImage, x: Int, top: Int, width: Int): Boolean =
        (top until top + 26).any { y -> (x until x + width).any { image.getRGB(it, y) shr 16 and 0xFF > 180 } }

    private fun runCli(vararg args: String): String {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val originalOut = System.out
        val originalErr = System.err
        System.setOut(PrintStream(out, true, StandardCharsets.UTF_8))
        System.setErr(PrintStream(err, true, StandardCharsets.UTF_8))
        val code = try {
            DeckCli.run(arrayOf(*args))
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
        }
        assertEquals(0, code, err.toString(StandardCharsets.UTF_8))
        return out.toString(StandardCharsets.UTF_8)
    }
}
