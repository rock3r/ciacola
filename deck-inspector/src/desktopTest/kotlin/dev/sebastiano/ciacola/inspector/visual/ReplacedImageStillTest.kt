package dev.sebastiano.ciacola.inspector.visual

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentAssetReloader
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * The pictures of the visual critique when an image file of the deck changes. Studio reloads a changed
 * image one to two seconds later, and not during an export, so a critique can still draw the old one.
 */
class ReplacedImageStillTest {
    private val folder: Path = Files.createTempDirectory("replaced-image-still")
    private var savedAt = 1_700_000_000_000L

    private val document = DeckDocument(
        id = "replaced-image-still",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s", title = "Photo", background = Fill.Image(ImageFillSpec("photo.png", fit = "cover")))),
    )
    private val lint = DocumentDeckLintController(
        DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded),
        deckDir = folder,
        assetsDir = folder,
    )

    /** Wired as Studio wires it. */
    private val coordinator = SlideStillCaptureCoordinator(
        store = VisualCaptureStore(folder.resolve("stills")),
        rendererFactory = ComposeSlideStillRendererFactory(DeckSpecimenRegistry.Empty, assetsRootDir = folder.toString(), fontsDir = null),
        assetFingerprints = { doc, index -> lint.assetFingerprints(doc, index) },
    )

    @AfterTest
    fun cleanUp() {
        lint.close()
        folder.toFile().deleteRecursively()
    }

    private fun savePhoto(rgb: Int) {
        val image = BufferedImage(64, 36, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, rgb)
        val file = folder.resolve("photo.png").toFile()
        ImageIO.write(image, "png", file)
        savedAt += 10_000L
        file.setLastModified(savedAt)
    }

    /** What Studio does every second: the second check that finds the same new file loads it. */
    private fun reloadImages() {
        val reloader = DocumentAssetReloader({ document }, folder.toString()) { true }
        repeat(2) { reloader.check() }
    }

    private suspend fun capture(): VisualCaptureResult =
        coordinator.capture(document, VisualCaptureRequest(themeNames = listOf("dark"), width = 320, height = 180))

    private fun VisualCaptureResult.photo(): String {
        val rgb = ImageIO.read(allStills.single().pngPath.toFile()).getRGB(160, 90)
        return if ((rgb shr 16 and 0xFF) > (rgb shr 8 and 0xFF)) "red" else "green"
    }

    @Test
    fun `a picture drawn before the new image loads is not kept as the picture of the new image`() = runBlocking {
        savePhoto(0xE01010)
        assertEquals("red", capture().photo())

        savePhoto(0x10C010)
        assertEquals("red", capture().photo(), "Studio has not loaded the new file yet")
        reloadImages()

        assertEquals("green", capture().photo())
    }

    /** A reload must not leave a trace: after a restart, a new picture means new questions for the model. */
    @Test
    fun `a picture of the new image is kept, also after a restart`() = runBlocking {
        savePhoto(0xE01010)
        capture()
        savePhoto(0x10C010)
        reloadImages()
        assertEquals("green", capture().photo())

        assertEquals(0, capture().capturedCount, "nothing changed since the last picture")
        val fromFilesOnly = DocumentDeckLintEngine().use { it.computeAssetFingerprints(folder, document, slideIndex = 0, assetsDir = folder) }
        assertEquals(fromFilesOnly, lint.assetFingerprints(document, 0), "a new process has reloaded nothing")
    }
}
