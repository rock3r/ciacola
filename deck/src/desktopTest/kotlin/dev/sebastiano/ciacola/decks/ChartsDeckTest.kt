package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The charts example deck validates and its bar chart renders in a headless still (#73). */
class ChartsDeckTest {

    private fun fixture() = listOf(File("docs/decks/charts.deck.json"), File("../docs/decks/charts.deck.json")).first { it.isFile }

    @Test
    fun `charts deck validates clean`() {
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(fixture().readText()))
        val problems = DeckDocumentCodec.validate(decoded.document).filter {
            it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LintWarning
        }
        assertTrue(problems.isEmpty(), "$problems")
    }

    @Test
    fun `the bar chart draws its bars after the entrance`() {
        val out = Files.createTempDirectory("ciacola-charts-")
        try {
            val exit = DeckAgentCli.runCli(
                arrayOf("--render-slides", "--deck=${fixture().absolutePath}", "--slides=1", "--beats=0,2", "--size=1920x1080", "--out=$out"),
            )
            assertEquals(0, exit)
            val manifest = Json.parseToJsonElement(Files.readString(out.resolve("manifest.json"))).jsonObject
            val beats = manifest["slides"]!!.jsonArray.first().jsonObject["beats"]!!.jsonArray
            fun colouredPixels(beat: Int): Int {
                val image = ImageIO.read(File(beats[beat].jsonObject["path"]!!.jsonPrimitive.content))
                // The chart fills 120,240 1680x740; bars are saturated, text and guides are not.
                var count = 0
                for (y in 250 until 970 step 2) for (x in 130 until 1790 step 2) {
                    val rgb = image.getRGB(x, y)
                    val r = rgb shr 16 and 0xFF
                    val g = rgb shr 8 and 0xFF
                    val b = rgb and 0xFF
                    if (max(r, max(g, b)) - min(r, min(g, b)) > 80) count++
                }
                return count
            }
            assertEquals(0, colouredPixels(0), "the chart waits for its entrance")
            assertTrue(colouredPixels(1) > 5_000, "bars are drawn once the chart has entered and changed")
        } finally {
            out.toFile().deleteRecursively()
        }
    }
}
