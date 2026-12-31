package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.ExportCoordinator
import dev.bnorm.storyboard.easel.export.ExportStatus
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.sebastiano.ciacola.buildPdfExportStoryboard
import dev.sebastiano.ciacola.core.logging.ExportLogObserver
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Exports of a `.ciacola` document that Studio only shows, whose files are in a temporary folder. */
@OptIn(ExperimentalPathApi::class)
class ExportOfViewedDocumentTest {
    private val root: Path = Files.createTempDirectory("ciacola-export-viewed-").toRealPath()
    private val document: Path = root.resolve("My talk.ciacola")
    private val target: Path = root.resolve("slide.png")
    private val sessions = mutableListOf<ActiveDeckSession>()

    @AfterTest
    fun cleanUp() {
        sessions.forEach { it.closeFiles() }
        // A background save can still write its last file when a test ends.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (runCatching { root.deleteRecursively() }.isFailure && System.nanoTime() < deadline) Thread.sleep(50)
    }

    private fun redPicture(): ByteArray {
        val image = BufferedImage(64, 36, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, 0xE01010)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun open(): ActiveDeckSession = runBlocking {
        val entry = assertNotNull(externalDeckEntryFor(document))
        preOpenDeckSession(entry, recoveryRootDir = root.resolve("recovery"), loadToken = 0, dataDir = root.resolve("data"))
    }.also { sessions += it }

    /** The document, open read-only because another session edits it. */
    private fun openViewed(): ActiveDeckSession {
        val deck = DeckDocument(
            id = "talk",
            title = "Talk",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "photo", background = Fill.Image(ImageFillSpec("photo.png", fit = "cover")))),
        )
        val entries = listOf(
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, CanonicalJson.print(deck).toByteArray()),
            CiacolaDocumentEntry.ofBytes("assets/photo.png", redPicture()),
        )
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), entries, overwrite = true)
        open()
        return open().also { assertTrue(sourceOf(it).isView) }
    }

    private fun sourceOf(session: ActiveDeckSession) = assertIs<DeckSource.File>(session.source)

    /** Exports the slide of [viewed] as Studio does. [whileChoosing] runs while the save dialog is open, and picks the file. */
    private fun export(viewed: ActiveDeckSession, whileChoosing: () -> Path?): ExportStatus? {
        val files = ExportedDocumentFiles(ExportLogObserver) { viewed.documentCopy }
        val coordinator = ExportCoordinator().apply { observer = files }
        val config = DocumentRenderConfig(themeName = "dark", assetsRootDir = resolveDeckAssetsRootDir(viewed.source, null))
        val provider = files.keptFor { buildPdfExportStoryboard(viewed.store.document, config) }
        runBlocking { StoryboardImageExporter(coordinator) { whileChoosing() }.export(provider(), Storyboard.Index(0, 0)) }
        return coordinator.status
    }

    private fun assertPictureIsInTheExport() {
        val image = ImageIO.read(target.toFile())
        val rgb = image.getRGB(image.width / 2, image.height / 2)
        assertTrue((rgb shr 16 and 0xFF) > 0xC0 && (rgb shr 8 and 0xFF) < 0x40, "the picture is missing: ${rgb.toUInt().toString(16)}")
    }

    @Test
    fun `an export has the pictures of the document when another deck opens`() {
        val viewed = openViewed()
        val deckFile = sourceOf(viewed).file
        val status = export(viewed) {
            viewed.closeFiles()
            assertTrue(Files.exists(deckFile), "the export still needs the files")
            target
        }
        assertNull(status)
        assertPictureIsInTheExport()
        assertTrue(Files.notExists(deckFile), "nothing needs the files after the export")
    }

    @Test
    fun `an export without a file lets the files go too`() {
        val viewed = openViewed()
        val deckFile = sourceOf(viewed).file
        export(viewed) {
            viewed.closeFiles()
            null
        }
        assertTrue(Files.notExists(deckFile))
    }

    @Test
    fun `the files stay after an export while the document is open`() {
        val viewed = openViewed()
        val deckFile = sourceOf(viewed).file
        assertNull(export(viewed) { target })
        assertPictureIsInTheExport()
        assertTrue(Files.exists(deckFile))
        viewed.closeFiles()
        assertTrue(Files.notExists(deckFile), "without an export, closing deletes the files at once")
    }
}
