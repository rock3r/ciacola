package dev.sebastiano.ciacola.decks

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The size and the place of the slide in the pictures and videos that the command-line tools make. */
class DefaultPictureSizeTest {
    private val folder = Files.createTempDirectory("ciacola-default-size-")

    @AfterTest
    fun cleanUp() {
        folder.toFile().deleteRecursively()
    }

    @Test
    fun `a widescreen deck gives 1280x720`() = assertRendered(deck(1920, 1080), 1280, 720)

    @Test
    fun `a 4 to 3 deck fills its picture`() = assertRendered(deck(1440, 1080), 960, 720)

    @Test
    fun `a portrait deck fills its picture`() {
        // 720 high would be 405 wide, an odd number, and the even widths beside it leave an empty line at an edge.
        assertRendered(deck(1080, 1920), 396, 704)
    }

    @Test
    fun `a stage no even size matches gets the closest one`() {
        val picture = render(deck(1179, 2556))
        assertEquals(listOf(0, 0), listOf(picture.width % 2, picture.height % 2), "${picture.width}x${picture.height}")
        assertTrue(picture.width in 298..332 && picture.height in 648..720, "${picture.width}x${picture.height}")
        assertEquals(1179.0 / 2556, picture.width.toDouble() / picture.height, 0.002)
    }

    @Test
    fun `captures and videos take the same size, also from a request file`() {
        val deck = deck(1440, 1080)
        assertTrue("960x720" in run("--export-video", "--deck=$deck", "--check-only"))

        run("--capture-frames", "--deck=$deck", "--slide=1", "--out=${folder.resolve("frames")}")
        assertFilled(onlyPng(folder.resolve("frames")), 960, 720)

        val request = folder.resolve("request.json")
        val out = folder.resolve("requested")
        Files.writeString(request, """{ "deck": "$deck", "frames": [ { "slide": "1" } ], "outDir": "$out" }""")
        run("--capture-request=$request")
        assertFilled(onlyPng(out), 960, 720)
    }

    @Test
    fun `a contact sheet too large for the shape of the deck is refused`() {
        val error = run(
            "--capture-frames", "--deck=${deck(1080, 1920)}", "--slide=1", "--sheet=beat", "--tiles=16", "--tile-width=1280",
            "--out=${folder.resolve("sheet")}",
            exitCode = 1,
        )
        assertTrue("too large" in error, error)
    }

    @Test
    fun `a size of another shape shows the slide in the middle, between black bands`() {
        val out = folder.resolve("square")
        run("--render-slides", "--deck=${deck(1920, 1080)}", "--size=320x320", "--out=$out")
        val picture = onlyPng(out)
        // The slide is 180 high, from 70 to 250.
        val column = listOf(0, 69, 70, 249, 250, 319).map { y -> picture.getRGB(160, y).toUInt().toString(16) }
        assertEquals(listOf("ff000000", "ff000000", "ff0000ff", "ff0000ff", "ff000000", "ff000000"), column)
    }

    @Test
    fun `a transparent slide stays transparent between the black bands`() {
        val out = folder.resolve("transparent")
        run("--render-slides", "--deck=${deck(1920, 1080, background = "#00000000")}", "--size=320x320", "--out=$out")
        val picture = onlyPng(out)
        assertEquals(listOf("ff000000", "0"), listOf(10, 160).map { y -> picture.getRGB(160, y).toUInt().toString(16) })
    }

    private fun assertRendered(deck: Path, width: Int, height: Int) = assertFilled(render(deck), width, height)

    private fun render(deck: Path): BufferedImage {
        val out = folder.resolve("stills")
        run("--render-slides", "--deck=$deck", "--out=$out")
        return onlyPng(out)
    }

    /** The picture has this size, and the blue slide reaches all its corners. */
    private fun assertFilled(picture: BufferedImage, width: Int, height: Int) {
        assertEquals("${width}x$height", "${picture.width}x${picture.height}")
        for (x in listOf(0, width - 1)) for (y in listOf(0, height - 1)) {
            assertEquals("ff0000ff", picture.getRGB(x, y).toUInt().toString(16), "the pixel at $x, $y")
        }
    }

    private fun onlyPng(folder: Path) = ImageIO.read(folder.toFile().walk().single { it.extension == "png" })

    private fun deck(width: Int, height: Int, background: String = "#0000FF"): Path = folder.resolve("deck.deck.json").also {
        Files.writeString(
            it,
            """
            {
              "format": 1,
              "id": "deck",
              "title": "Default size",
              "stage": { "width": $width, "height": $height },
              "defaultTheme": "dark",
              "themes": { "dark": { "preset": "stageDark", "colors": { "background": "#0000FF", "foreground": "#FFFFFF" } } },
              "slides": [ { "id": "s", "background": "$background", "beats": [ { "autoAdvanceMs": 100 } ], "transition": { "type": "none" } } ]
            }
            """.trimIndent(),
        )
    }

    /** Runs the tool and returns everything it printed. */
    private fun run(vararg args: String, exitCode: Int = 0): String {
        val oldOut = System.out
        val oldErr = System.err
        val printed = ByteArrayOutputStream()
        val stream = PrintStream(printed, true)
        System.setOut(stream)
        System.setErr(stream)
        val code = try {
            DeckAgentCli.runCli(arrayOf(*args))
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        assertEquals(exitCode, code, printed.toString())
        return printed.toString()
    }
}
