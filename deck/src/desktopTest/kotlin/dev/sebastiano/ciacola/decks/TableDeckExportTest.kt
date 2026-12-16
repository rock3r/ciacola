package dev.sebastiano.ciacola.decks

import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sample table in the charts deck (#166) exports: the still renderer (shared by PNG and PDF
 * export) draws it after its entrance and not before, and the MP4 export plays its slide.
 */
class TableDeckExportTest {

    private fun fixture() = listOf(File("docs/decks/charts.deck.json"), File("../docs/decks/charts.deck.json")).first { it.isFile }

    /** The table slide is the deck's fourth. */
    private val slide = "4"

    @Test
    fun `the still export draws the table once it has entered`() {
        val out = Files.createTempDirectory("ciacola-table-")
        try {
            val exit = DeckAgentCli.runCli(
                arrayOf("--render-slides", "--deck=${fixture().absolutePath}", "--slides=$slide", "--beats=0,1", "--size=1920x1080", "--out=$out"),
            )
            assertEquals(0, exit)
            val manifest = Json.parseToJsonElement(Files.readString(out.resolve("manifest.json"))).jsonObject
            val beats = manifest["slides"]!!.jsonArray.first().jsonObject["beats"]!!.jsonArray
            fun distinctColours(beat: Int): Int {
                val image = ImageIO.read(File(beats[beat].jsonObject["path"]!!.jsonPrimitive.content))
                // The table fills 120,260 1680x600: the header fill, bands, rules and text.
                val colours = HashSet<Int>()
                for (y in 270 until 850 step 3) for (x in 130 until 1790 step 3) colours += image.getRGB(x, y) and 0xF0F0F0
                return colours.size
            }
            assertTrue(distinctColours(0) <= 2, "the table waits for its entrance: ${distinctColours(0)} colours")
            assertTrue(distinctColours(1) > 4, "fills, rules and text are drawn once the table has entered: ${distinctColours(1)} colours")
        } finally {
            out.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the video export plays the table slide`() {
        val out = Files.createTempDirectory("ciacola-table-video-")
        try {
            val mp4 = out.resolve("table.mp4")
            val exit = DeckAgentCli.runCli(
                arrayOf("--export-video", "--deck=${fixture().absolutePath}", "--slides=$slide", "--fps=10", "--size=480x270", "--out=$mp4"),
            )
            assertEquals(0, exit)
            assertTrue(Files.isRegularFile(mp4) && Files.size(mp4) > 100L, "an MP4 is written")
        } finally {
            out.toFile().deleteRecursively()
        }
    }
}
