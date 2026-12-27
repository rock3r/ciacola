package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.BeatExportSpan
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The flash check of `export-video`: with frames made here, and with a small deck that is drawn for real. */
class DeckVideoFlashCheckTest {
    private val width = 192
    private val height = 108

    private class FakeEncoder : VideoFrameSink {
        val frames = ArrayList<ByteArray>()
        var isFinished = false

        override suspend fun writeFrame(rgbaBytes: ByteArray) {
            frames += rgbaBytes
        }

        override suspend fun finish() {
            isFinished = true
        }

        override fun abort() = Unit
    }

    private fun frame(level: Int) = ByteArray(width * height * 4) { if (it % 4 == 3) -1 else level.toByte() }

    private fun span(slide: Int, beat: Int, start: Int, end: Int) = ExportedBeatSpan(
        beatOrdinal = 0,
        originalSlideNumber1Based = slide,
        slideId = "s$slide",
        slideTitle = "Secret title",
        beatIndex = beat,
        span = BeatExportSpan(
            beatOrdinal = 0,
            index = Storyboard.Index(slide - 1, beat),
            transitionStartFrame = start,
            holdStartFrame = start,
            endFrameExclusive = end,
            fps = 40,
        ),
    )

    /** One second and a half at 40 fps, with [flashes] flashes of 0.2 s that start at 0.2 s. */
    private fun play(check: VideoFlashCheck, flashes: Int) = runBlocking {
        val sink = check.openSink(Path.of("unused.mp4"), width, height, 40)
        for (index in 0 until 60) {
            val part = if (index < 8) -1 else (index - 8) / 4
            sink.writeFrame(frame(if (part in 0 until flashes * 2 && part % 2 == 0) 255 else 0))
        }
        sink.finish()
    }

    @Test
    fun `four flashes give a warning with the slide, the place and the time`() {
        val encoder = FakeEncoder()
        val check = VideoFlashCheck(openEncoder = { _, _, _, _ -> encoder })
        play(check, flashes = 4)

        assertEquals(60, encoder.frames.size, "every frame still reaches the encoder")
        assertContentEquals(frame(255), encoder.frames[8])
        assertTrue(encoder.isFinished)

        val before = span(slide = 2, beat = 0, start = 0, end = 4)
        val during = span(slide = 3, beat = 1, start = 4, end = 60)
        val warnings = check.warnings(listOf(before, during))
        assertEquals(
            "Warning: Slide 3, Build Step 2 flashes up to 4 times in one second, over most of the slide, " +
                "from 0.2 s to 0.9 s in the video.",
            warnings.first(),
        )
        assertEquals(2, warnings.size, "one line for the flashes and one with advice: $warnings")
        assertEquals("", check.label(before))
        assertEquals("general", check.label(during))
    }

    @Test
    fun `three flashes give no warning`() {
        val check = VideoFlashCheck(writesVideo = false)
        play(check, flashes = 3)
        val span = span(slide = 1, beat = 0, start = 0, end = 60)
        assertEquals(emptyList(), check.warnings(listOf(span)))
        assertEquals("", check.label(span))
    }

    @Test
    fun `check-only draws a deck, warns about its flashes and writes no files`() {
        val folder = Files.createTempDirectory("ciacola-flash-check-")
        try {
            // Slides that cut from black to white and back, one frame or a few each.
            val flashing = folder.resolve("flashing.deck.json")
            Files.writeString(flashing, deck("flashing", (1..16).map { if (it % 2 == 0) "#FFFFFF" else "#000000" }))
            val (code, out, err) = checkOnly(flashing)
            assertEquals(0, code, "$out\n$err")
            assertTrue("Warning: Slides " in err, "$out\n$err")
            assertTrue("1 flash warning." in out, "$out\n$err")

            val calm = folder.resolve("calm.deck.json")
            Files.writeString(calm, deck("calm", List(4) { "#000000" }))
            val (calmCode, calmOut, calmErr) = checkOnly(calm)
            assertEquals(0, calmCode, "$calmOut\n$calmErr")
            assertFalse("Warning:" in calmErr, calmErr)
            assertTrue("no quick flashes found" in calmOut, calmOut)

            val names = Files.list(folder).use { files -> files.map { it.fileName.toString() }.sorted().toList() }
            assertEquals(listOf("calm.deck.json", "flashing.deck.json"), names)
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun `check-only refuses an output file`() {
        val (code, _, err) = run("--export-video", "--deck=nope", "--check-only", "--out=x.mp4")
        assertEquals(1, code)
        assertTrue("--check-only writes no files" in err, err)
    }

    private fun checkOnly(deck: Path) =
        run("--export-video", "--deck=${deck.toAbsolutePath()}", "--check-only", "--fps=60", "--size=192x108")

    private fun deck(id: String, backgrounds: List<String>): String {
        val slides = backgrounds.mapIndexed { index, color ->
            """{ "id": "s$index", "background": "$color", "beats": [ { "autoAdvanceMs": 17 } ], "transition": { "type": "none" } }"""
        }
        return """
            {
              "format": 1,
              "id": "$id",
              "title": "Flash check",
              "defaultTheme": "dark",
              "themes": { "dark": { "preset": "stageDark", "colors": { "background": "#000000", "foreground": "#FFFFFF" } } },
              "slides": [ ${slides.joinToString(",\n")} ]
            }
        """.trimIndent()
    }

    private fun run(vararg args: String): Triple<Int, String, String> {
        val oldOut = System.out
        val oldErr = System.err
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        System.setOut(PrintStream(out, true, Charsets.UTF_8))
        System.setErr(PrintStream(err, true, Charsets.UTF_8))
        return try {
            Triple(DeckAgentCli.runCli(arrayOf(*args)), out.toString(Charsets.UTF_8), err.toString(Charsets.UTF_8))
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
    }
}
