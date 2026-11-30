package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.ZoomNavigation
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The zoom navigation example deck validates and its reprises resolve to the hub's nodes. */
class ZoomNavigationDeckTest {

    private fun fixture() = listOf(File("docs/decks/zoom-navigation.deck.json"), File("../docs/decks/zoom-navigation.deck.json")).first { it.isFile }

    @Test
    fun `zoom navigation deck validates and resolves its reprises`() {
        val file = fixture()
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val problems = DeckDocumentCodec.validate(decoded.document).filter {
            it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LintWarning
        }
        assertTrue(problems.isEmpty(), "$problems")
        val resolved = ZoomNavigation.resolveReprises(decoded.document)
        val hubNodes = resolved.slides.first { it.id == "hub" }.nodes.map { it.id }
        assertEquals(hubNodes, resolved.slides.first { it.id == "hub-3" }.nodes.map { it.id })
    }

    @Test
    fun `hub thumbnails draw the target slide's content, not just its background`() {
        val out = Files.createTempDirectory("ciacola-zoom-thumb-")
        try {
            val exit = DeckAgentCli.runCli(
                arrayOf("--render-slides", "--deck=${fixture().absolutePath}", "--slides=1", "--beats=0", "--size=1920x1080", "--out=$out"),
            )
            assertEquals(0, exit)
            val manifest = Json.parseToJsonElement(Files.readString(out.resolve("manifest.json"))).jsonObject
            val png = manifest["slides"]!!.jsonArray.first().jsonObject["beats"]!!.jsonArray.first().jsonObject["path"]!!.jsonPrimitive.content
            val image = ImageIO.read(File(png))
            // The "Basics" thumbnail fills 160,380 480x270 on a #1E3A8A slide; its title text is near white.
            var bright = 0
            for (y in 390 until 640) for (x in 170 until 630) {
                val rgb = image.getRGB(x, y)
                if ((rgb shr 16 and 0xFF) > 200 && (rgb shr 8 and 0xFF) > 200 && (rgb and 0xFF) > 200) bright++
            }
            assertTrue(bright > 50, "Expected the thumbnail to show the target's text, found $bright bright pixels")
        } finally {
            out.toFile().deleteRecursively()
        }
    }
}
