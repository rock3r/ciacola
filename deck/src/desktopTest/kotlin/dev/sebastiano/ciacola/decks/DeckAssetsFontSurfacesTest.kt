package dev.sebastiano.ciacola.decks

import androidx.compose.ui.ImageComposeScene
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.export.StoryboardVideoExporter
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.VideoExportSessionHolder
import dev.sebastiano.ciacola.buildPdfExportStoryboard
import dev.sebastiano.ciacola.buildVideoExportStoryboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.studio.buildPerThumbnailOverviewStoryboard
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/**
 * A font embedded under `<deckId>.assets/fonts/<slug>-<rev8>/` (#34) draws the same pixels on every
 * surface that renders a deck: the headless `renderSlides`, `exportVideo` and `lintDeck` commands,
 * and the storyboards that Studio builds for the presenter previews, Overview, PDF export and video
 * export.
 *
 * Three decks hold the same slide with text in the family `Embedded Face`:
 * - `embedded` loads the face from its assets folder, as the Google Fonts embedder stores it;
 * - `control` loads the same font file from the app's bundled fonts;
 * - `missing` names a file that does not exist, so the text falls back to the default family.
 *
 * Each surface must draw `embedded` exactly like `control`, and differently from `missing`. The
 * second check proves that the face really changes the pixels, so the first one means something.
 */
class DeckAssetsFontSurfacesTest {

    private val dir: Path = Files.createTempDirectory("ciacola-assets-font-surfaces-")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun bundledFont(): File = listOf(
        File("src/desktopMain/resources/fonts/$BUNDLED_FILE"),
        File("deck/src/desktopMain/resources/fonts/$BUNDLED_FILE"),
    ).first { it.isFile }

    /** Writes the three decks and the embedded copy of the font, and returns their deck files. */
    private fun writeDecks(): Map<String, Path> {
        val embeddedFont = dir.resolve("embedded.assets/$EMBEDDED_SRC")
        Files.createDirectories(embeddedFont.parent)
        Files.copy(bundledFont().toPath(), embeddedFont)
        return mapOf(
            "embedded" to EMBEDDED_SRC,
            "control" to "fonts/$BUNDLED_FILE",
            "missing" to "fonts/missing-0a1b2c3d/Missing[wdth,wght].ttf",
        ).mapValues { (id, src) ->
            dir.resolve("$id.deck.json").also { Files.writeString(it, deckJson(id, src), StandardCharsets.UTF_8) }
        }
    }

    @Test
    fun renderSlidesDrawsTheEmbeddedFace() = assertRenderSlidesDrawsTheEmbeddedFace(writeDecks())

    /** The file and its folder get another name, and the id in the file stays `embedded`. */
    @Test
    fun renderSlidesDrawsTheEmbeddedFaceOfARenamedDeck() {
        val decks = writeDecks()
        Files.move(dir.resolve("embedded.assets"), dir.resolve("embedded-2026.assets"))
        val renamed = Files.move(decks.getValue("embedded"), dir.resolve("embedded-2026.deck.json"))
        assertRenderSlidesDrawsTheEmbeddedFace(decks + ("embedded" to renamed))
    }

    private fun assertRenderSlidesDrawsTheEmbeddedFace(decks: Map<String, Path>) {
        val pixels = decks.mapValues { (id, deck) ->
            val out = dir.resolve("render-$id")
            val exit = DeckAgentCli.runCli(arrayOf("--render-slides", "--deck=$deck", "--size=960x540", "--out=$out"))
            assertEquals(0, exit, "renderSlides succeeds for $id")
            val manifest = Json.parseToJsonElement(Files.readString(out.resolve("manifest.json"))).jsonObject
            val png = manifest["slides"]!!.jsonArray.single().jsonObject["beats"]!!.jsonArray.single().jsonObject["path"]!!.jsonPrimitive.content
            val image = ImageIO.read(File(png))
            IntArray(image.width * image.height).also { image.getRGB(0, 0, image.width, image.height, it, 0, image.width) }
        }
        assertSameAsControlAndNotMissing("renderSlides", pixels)
    }

    @Test
    fun exportVideoDrawsTheEmbeddedFace() {
        val decks = writeDecks()
        val previous = DeckAgentCli.videoExporterFactory
        try {
            val frames = decks.mapValues { (id, deck) ->
                var last: ByteArray? = null
                DeckAgentCli.videoExporterFactory = { fps, hold, size, onBeatSpan, _, _, _ ->
                    StoryboardVideoExporter(
                        fps = fps,
                        ffmpegChecker = { true },
                        sinkFactory = { path, _, _, _ ->
                            object : VideoFrameSink {
                                override suspend fun writeFrame(rgbaBytes: ByteArray) {
                                    last = rgbaBytes.copyOf()
                                }

                                override suspend fun finish() {
                                    Files.write(path, byteArrayOf(0))
                                }

                                override fun abort() = Unit
                            }
                        },
                        holdDurationForState = hold,
                        outputSize = size,
                        onBeatSpan = onBeatSpan,
                    )
                }
                val exit = quietly {
                    DeckAgentCli.runCli(arrayOf("--export-video", "--deck=$deck", "--fps=5", "--size=480x270", "--out=${dir.resolve("$id.mp4")}"))
                }
                assertEquals(0, exit, "exportVideo succeeds for $id")
                assertNotNull(last, "exportVideo writes frames for $id").toIntPixels()
            }
            assertSameAsControlAndNotMissing("exportVideo", frames)
        } finally {
            DeckAgentCli.videoExporterFactory = previous
        }
    }

    @Test
    fun lintDeckFindsTheEmbeddedFileAndItsAxes() {
        val decks = writeDecks()
        fun codes(id: String): List<String> {
            val (exit, out) = captureStdout { DeckAgentCli.runCli(arrayOf("--lint", "--deck=${decks.getValue(id)}", "--insights=off", "--json")) }
            assertTrue(exit == 0 || exit == 1, "lintDeck runs for $id: $out")
            return Json.parseToJsonElement(out).jsonObject["issues"]!!.jsonArray.map { it.jsonObject["code"]!!.jsonPrimitive.content }
        }
        val embedded = codes("embedded")
        assertFalse(embedded.any { it.startsWith("FONT_") }, "the embedded file and its wght axis are found: $embedded")
        assertEquals(codes("control").filter { it.startsWith("FONT_") }, embedded.filter { it.startsWith("FONT_") })
        assertTrue("FONT_FILE_NOT_FOUND" in codes("missing"), "a missing file is reported, so the check is live")
    }

    /**
     * The storyboards Studio builds from its still config (presenter current and next previews,
     * Overview thumbnails, PDF export and the video export's render pass). Studio sets the config's
     * `fontsDir` with [resolveDeckFontsDir], as this test does.
     */
    @Test
    fun studioPresenterOverviewPdfAndVideoStoryboardsDrawTheEmbeddedFace() {
        val decks = writeDecks()
        val documents = decks.mapValues { (_, deck) -> decode(deck) }
        fun config(deck: Path) = DocumentRenderConfig(
            themeName = "dark",
            reducedMotion = true,
            fontsDir = resolveDeckFontsDir(DeckSource.File(deck, assetsDir = null)),
        )
        val surfaces: Map<String, (DeckDocument, DocumentRenderConfig) -> Storyboard> = mapOf(
            "presenter preview" to { doc, config -> buildDocumentStoryboard(RenderSession.forStill(documentSnapshot = doc), config) },
            "Overview" to { doc, config -> buildPerThumbnailOverviewStoryboard(doc, config) },
            "PDF export" to { doc, config -> buildPdfExportStoryboard(doc, config) },
            "video export" to { doc, config -> buildVideoExportStoryboard(doc, config, VideoExportSessionHolder()) },
        )
        for ((surface, build) in surfaces) {
            val pixels = documents.mapValues { (id, doc) -> renderFirstBeat(build(doc, config(decks.getValue(id)))) }
            assertSameAsControlAndNotMissing(surface, pixels)
        }
    }

    private fun assertSameAsControlAndNotMissing(surface: String, pixels: Map<String, IntArray>) {
        val embedded = pixels.getValue("embedded")
        assertTrue(embedded.contentEquals(pixels.getValue("control")), "$surface draws the embedded face like the bundled copy of the same file")
        assertFalse(embedded.contentEquals(pixels.getValue("missing")), "$surface draws the face, not the default family")
    }

    private fun decode(deck: Path): DeckDocument {
        val result = DeckDocumentCodec.decode(rawText = Files.readString(deck))
        return assertNotNull((result as? DeckDecodeResult.Success)?.document, "$deck decodes: $result")
    }

    /** Renders the first beat of [storyboard] offscreen, the way the CLI renders a still. */
    private fun renderFirstBeat(storyboard: Storyboard): IntArray = OffscreenSceneThread.invokeAndWait {
        val width = 480
        val height = 270
        val scene = ImageComposeScene(width = width, height = height, density = storyboard.format.density, coroutineContext = Dispatchers.Unconfined) {
            Easel(rememberAnimatic(initialIndex = Storyboard.Index(0, 0), storyboard = { storyboard }), mode = SceneMode.Preview)
        }
        val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        val bitmap = Bitmap().apply { allocPixels(info) }
        try {
            var tick = 0L
            repeat(4) { scene.render((tick++) * 16_000_000L).close() }
            var settle = 0
            while (scene.hasInvalidations() && settle++ < 10) scene.render((tick++) * 16_000_000L).close()
            val image = scene.render((tick++) * 16_000_000L)
            try {
                check(image.readPixels(bitmap, 0, 0)) { "the scene has no pixels" }
            } finally {
                image.close()
            }
            checkNotNull(bitmap.readPixels(info, width * 4, 0, 0)).toIntPixels()
        } finally {
            bitmap.close()
            scene.close()
        }
    }

    private fun ByteArray.toIntPixels(): IntArray = IntArray(size / 4) { i ->
        val o = i * 4
        ((this[o].toInt() and 0xFF) shl 16) or ((this[o + 1].toInt() and 0xFF) shl 8) or (this[o + 2].toInt() and 0xFF) or
            ((this[o + 3].toInt() and 0xFF) shl 24)
    }

    private fun quietly(block: () -> Int): Int = captureStdout(block).first

    private fun captureStdout(block: () -> Int): Pair<Int, String> {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer, true, StandardCharsets.UTF_8))
        return try {
            block() to buffer.toString(StandardCharsets.UTF_8)
        } finally {
            System.setOut(original)
        }
    }

    private companion object {
        const val BUNDLED_FILE = "Fredoka-VariableFont_wdth_wght.ttf"

        /** The folder name the Google Fonts embedder uses when `fonts/<slug>/` is taken: `<slug>-<rev8>`. */
        const val EMBEDDED_SRC = "fonts/fredoka-0a1b2c3d/Fredoka[wdth,wght].ttf"

        fun deckJson(id: String, src: String): String =
            """
            {
              "format": 1,
              "id": "$id",
              "title": "Embedded font",
              "defaultTheme": "dark",
              "themes": { "dark": { "preset": "stageDark" } },
              "fonts": [
                { "family": "Inter", "src": "fonts/Inter-Regular.ttf", "weight": 400 },
                { "family": "Embedded Face", "src": "$src", "variable": true }
              ],
              "slides": [
                {
                  "id": "s1",
                  "title": "Embedded",
                  "nodes": [
                    {
                      "id": "t1",
                      "frame": { "x": 120, "y": 300, "w": 1680, "h": 400 },
                      "text": { "value": "Hamburgefonstiv 0123", "font": "Embedded Face", "size": 160, "weight": 600, "axes": { "wght": 600 } }
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
    }
}
