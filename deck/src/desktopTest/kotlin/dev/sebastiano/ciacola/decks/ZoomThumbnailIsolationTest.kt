package dev.sebastiano.ciacola.decks

import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A zoom thumbnail draws its target as the target looks (its palette, its connectors) without
 * leaking into the hub: hub connectors never bind to the thumbnail's nodes.
 */
class ZoomThumbnailIsolationTest {

    // The target uses a "warm" palette (orange canvas) the hub does not; its connector is yellow.
    // The hub has a magenta connector between ids that exist only on the target.
    private val deckJson = """
        {
          "format": 1,
          "id": "zoom-thumbnail-isolation",
          "title": "Zoom thumbnail isolation",
          "stage": { "width": 1920, "height": 1080 },
          "palettes": { "warm": { "canvas": "#C2410C" } },
          "slides": [
            {
              "id": "hub",
              "background": "#0B0D12",
              "nodes": [
                { "id": "toT", "frame": { "x": 160, "y": 380, "w": 480, "h": 270 }, "zoom": { "target": "t" } },
                { "id": "hubLink", "connector": { "from": "a", "to": "b", "stroke": { "color": "#FF00FF", "width": 8 } } }
              ],
              "transition": { "type": "zoom", "via": "toT" }
            },
            {
              "id": "t",
              "palette": "warm",
              "nodes": [
                { "id": "a", "frame": { "x": 200, "y": 200, "w": 300, "h": 200 }, "shape": { "geometry": "rect", "fill": "#22C55E" } },
                { "id": "b", "frame": { "x": 1400, "y": 700, "w": 300, "h": 200 }, "shape": { "geometry": "rect", "fill": "#22C55E" } },
                { "id": "tLink", "connector": { "from": "a", "to": "b", "stroke": { "color": "#FACC15", "width": 24 } } }
              ]
            }
          ]
        }
    """.trimIndent()

    private fun renderHub(): BufferedImage {
        val dir = Files.createTempDirectory("ciacola-zoom-isolation-")
        try {
            val deck = dir.resolve("zoom-thumbnail-isolation.deck.json").toFile().apply { writeText(deckJson) }
            val out = dir.resolve("out")
            val exit = DeckAgentCli.runCli(
                arrayOf("--render-slides", "--deck=${deck.absolutePath}", "--slides=1", "--beats=0", "--size=1920x1080", "--out=$out"),
            )
            assertEquals(0, exit)
            val manifest = Json.parseToJsonElement(Files.readString(out.resolve("manifest.json"))).jsonObject
            val png = manifest["slides"]!!.jsonArray.first().jsonObject["beats"]!!.jsonArray.first().jsonObject["path"]!!.jsonPrimitive.content
            return ImageIO.read(File(png))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun count(image: BufferedImage, x: IntRange, y: IntRange, r: Int, g: Int, b: Int, tol: Int = 40): Int {
        var n = 0
        for (yy in y) for (xx in x) {
            val rgb = image.getRGB(xx, yy)
            if (abs((rgb shr 16 and 0xFF) - r) <= tol && abs((rgb shr 8 and 0xFF) - g) <= tol && abs((rgb and 0xFF) - b) <= tol) n++
        }
        return n
    }

    @Test
    fun `the thumbnail uses the target's palette and draws its connectors, and the hub's do not bind to it`() {
        val image = renderHub()
        val thumbX = 170 until 630
        val thumbY = 390 until 640
        val orange = count(image, thumbX, thumbY, 0xC2, 0x41, 0x0C)
        assertTrue(orange > 20_000, "thumbnail background is the target palette's canvas (orange pixels=$orange)")
        val yellow = count(image, thumbX, thumbY, 0xFA, 0xCC, 0x15)
        assertTrue(yellow > 20, "the target's connector draws inside the thumbnail (yellow pixels=$yellow)")
        val magenta = count(image, 0 until image.width, 0 until image.height, 0xFF, 0x00, 0xFF)
        assertEquals(0, magenta, "a hub connector must not bind to nodes inside a thumbnail")
    }
}
