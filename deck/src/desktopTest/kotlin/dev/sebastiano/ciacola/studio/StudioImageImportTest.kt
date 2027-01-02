package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher

/** Importing an image keeps every image that the deck already uses, and never loses the new one silently. */
@OptIn(ExperimentalCoroutinesApi::class)
class StudioImageImportTest {
    private val temp: Path = Files.createTempDirectory("ciacola-image-import")
    private val deckDir: Path = Files.createDirectories(temp.resolve("deck"))
    private val outside: Path = Files.createDirectories(temp.resolve("outside"))
    private val dispatcher = StandardTestDispatcher()
    private val job = SupervisorJob()

    @AfterTest
    fun cleanUp() {
        job.cancel()
        temp.toFile().deleteRecursively()
    }

    /** Writes a square PNG. A different [size] gives a different file. */
    private fun png(file: Path, size: Int): Path {
        Files.createDirectories(file.parent)
        ImageIO.write(BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB), "png", file.toFile())
        return file
    }

    private fun importImage(source: Path, assetsDir: Path?): ImageImportOutcome =
        importImageAssetWithResult(sourceFile = source, deckId = "talk", deckDir = deckDir, assetsDir = assetsDir)

    @Test
    fun importDoesNotHideAnImageBesideTheDeckFile() {
        png(deckDir.resolve("hero.png"), 8)
        val chosen = png(outside.resolve("hero.png"), 16)

        assertEquals("hero-2.png", importImage(chosen, assetsDir = null).relativeSrc)

        val assets = deckDir.resolve("talk.assets")
        assertFalse(Files.exists(assets.resolve("hero.png")), "slides that show hero.png must keep the file beside the deck")
        assertContentEquals(Files.readAllBytes(chosen), Files.readAllBytes(assets.resolve("hero-2.png")))
    }

    /** Windows refuses to delete or replace a read-only file, so the deck could not change its own image later. */
    @Test
    fun theDeckCanChangeItsCopyOfAReadOnlyImage() {
        val chosen = png(outside.resolve("hero.png"), 16)
        assertTrue(chosen.toFile().setReadOnly())
        try {
            assertEquals("hero.png", importImage(chosen, assetsDir = null).relativeSrc)
            assertTrue(Files.isWritable(deckDir.resolve("talk.assets").resolve("hero.png")))
        } finally {
            chosen.toFile().setWritable(true)
        }
    }

    /** Without the check, this fails only on a disk that keeps upper and lower case apart, as on Linux. */
    @Test
    fun importNeverAddsANameThatDiffersOnlyByCase() {
        val assets = deckDir.resolve("talk.assets")
        png(assets.resolve("Logo.png"), 8)
        val chosen = png(outside.resolve("logo.png"), 16)

        assertEquals("logo-2.png", importImage(chosen, assetsDir = assets).relativeSrc)
        assertEquals(listOf("Logo.png", "logo-2.png"), assets.toFile().list().orEmpty().sorted())
    }

    /** macOS gives an accented letter as two characters, other systems as one. */
    @Test
    fun anAccentedNameKeepsItsLetters() {
        val composed = png(outside.resolve("Citt\u00e0.png"), 8)
        val split = png(outside.resolve("mac/Fe\u0302te.png"), 16)

        assertEquals("Citta.png", importImage(composed, assetsDir = null).relativeSrc)
        assertEquals("Fete.png", importImage(split, assetsDir = null).relativeSrc)
    }

    @Test
    fun importOfTheImageBesideTheDeckFileKeepsItsName() {
        val beside = png(deckDir.resolve("hero.png"), 8)

        assertEquals("hero.png", importImage(beside, assetsDir = null).relativeSrc)
        assertTrue(Files.isRegularFile(deckDir.resolve("talk.assets/hero.png")))
    }

    @Test
    fun importIntoARenamedDeckDoesNotHideImagesInItsOldFolder() {
        val renamed = Files.createDirectories(deckDir.resolve("talk-v2.assets"))
        png(deckDir.resolve("talk.assets/logo.png"), 8)
        val chosen = png(outside.resolve("logo.png"), 16)

        assertEquals("logo-2.png", importImage(chosen, assetsDir = renamed).relativeSrc)
        assertFalse(Files.exists(renamed.resolve("logo.png")))
    }

    @Test
    fun pickingAnImageHiddenByAnotherWithItsNameImportsThePickedOne() {
        val renamed = deckDir.resolve("talk-v2.assets")
        png(renamed.resolve("logo.png"), 8)
        val picked = png(deckDir.resolve("talk.assets/logo.png"), 16)

        val src = assertNotNull(importImage(picked, assetsDir = renamed).relativeSrc)
        assertContentEquals(Files.readAllBytes(picked), Files.readAllBytes(renamed.resolve(src)))
    }

    @Test
    fun importKeepsALinkToAFileThatIsNotThereNow() {
        val assets = Files.createDirectories(deckDir.resolve("talk.assets"))
        val link = Files.createSymbolicLink(assets.resolve("hero.png"), temp.resolve("unplugged-drive/hero.png"))
        val chosen = png(outside.resolve("hero.png"), 16)

        assertEquals("hero-2.png", importImage(chosen, assetsDir = assets).relativeSrc)
        assertTrue(Files.isSymbolicLink(link), "the link must still be there when the drive comes back")
        assertTrue(Files.isRegularFile(assets.resolve("hero-2.png"), LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun fileThatIsNotAnImageIsReportedAndNotCopied() {
        val assets = Files.createDirectories(deckDir.resolve("talk.assets"))
        val page = outside.resolve("photo.jpg").also { Files.writeString(it, "<html>Not found</html>") }
        val renamedPng = png(outside.resolve("drawing.svg"), 8)

        for (file in listOf(page, renamedPng)) {
            val outcome = importImage(file, assetsDir = assets)
            assertNull(outcome.relativeSrc, "$file")
            assertTrue(file.fileName.toString() in assertNotNull(outcome.errorMessage), "the message names the file")
        }
        assertEquals(emptyList(), assets.toFile().list().orEmpty().toList())
    }

    @Test
    fun aDiskErrorSaysWhyWithoutAPathInTheDeckFolder() {
        val chosen = png(outside.resolve("hero.png"), 8)
        val taken = deckDir.resolve("taken.assets").also { Files.writeString(it, "") }
        val locked = Files.createDirectories(deckDir.resolve("locked.assets")).also { it.toFile().setWritable(false) }
        val expected = buildMap {
            put(taken, "Could not import image 'hero.png'. A file is in the place of a folder.")
            // The administrator of a computer can write there anyway.
            if (!Files.isWritable(locked)) put(locked, "Could not import image 'hero.png'. Ciacola has no permission to use the file or its folder.")
        }
        try {
            for ((assets, message) in expected) assertEquals(message, importImage(chosen, assetsDir = assets).errorMessage)
        } finally {
            locked.toFile().setWritable(true)
        }
    }

    @Test
    fun readableImagesImportWhateverTheirNameOrRasterExtension() {
        val assets = deckDir.resolve("talk.assets")
        val pngNamedJpg = png(outside.resolve("holiday photo (1).JPG"), 8)
        val svg = outside.resolve("icon.svg").also {
            Files.writeString(it, """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 4 4"><rect width="4" height="4"/></svg>""")
        }

        for (file in listOf(pngNamedJpg, svg)) {
            val outcome = importImage(file, assetsDir = assets)
            assertNull(outcome.errorMessage)
            assertTrue(Files.isRegularFile(assets.resolve(assertNotNull(outcome.relativeSrc))))
        }
    }

    @Test
    fun theSameFileImportedTwiceIsCopiedOnce() {
        // Another image has the name, so the copy is `hero-2.png`: the second import finds that one.
        png(deckDir.resolve("hero.png"), 8)
        val chosen = png(outside.resolve("hero.png"), 16)
        val changed = png(outside.resolve("later/hero.png"), 32)

        val sources = listOf(chosen, chosen, changed, changed).map { importImage(it, assetsDir = null).relativeSrc }

        assertEquals(listOf<String?>("hero-2.png", "hero-2.png", "hero-3.png", "hero-3.png"), sources)
        assertEquals(listOf("hero-2.png", "hero-3.png"), deckDir.resolve("talk.assets").toFile().list().orEmpty().sorted())
    }

    /** Writes a GIF with [frames] frames under any name. */
    private fun gif(file: Path, frames: Int): Path {
        Files.createDirectories(file.parent)
        val writer = ImageIO.getImageWritersBySuffix("gif").next()
        ImageIO.createImageOutputStream(file.toFile()).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            repeat(frames) { writer.writeToSequence(IIOImage(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), null, null), null) }
            writer.endWriteSequence()
        }
        writer.dispose()
        return file
    }

    @Test
    fun anAnimationWithAStillImagesNameGetsAnExtensionThatPlays() {
        val assets = deckDir.resolve("talk.assets")
        val fromOutside = gif(outside.resolve("spin.png"), frames = 2)
        val inTheDeck = gif(assets.resolve("loop.jpg"), frames = 2)
        val still = gif(outside.resolve("still.png"), frames = 1)

        val sources = listOf(fromOutside, inTheDeck, still).map { importImage(it, assetsDir = assets).relativeSrc }

        assertEquals(listOf<String?>("spin.gif", "loop.gif", "still.png"), sources)
        assertContentEquals(Files.readAllBytes(fromOutside), Files.readAllBytes(assets.resolve("spin.gif")))
        assertTrue(Files.isRegularFile(inTheDeck), "a slide can already show the file under its old name")
    }

    private class Studio(val workspace: StudioWorkspaceController, val element: DocumentElementInspectorController) {
        val store: DeckDocumentStore get() = workspace.store
        val images get() = store.document.slides.single().nodes.mapNotNull { it.image?.src }
    }

    private fun studio(chosen: Path, assetsDir: Path? = null): Studio {
        val store = DeckDocumentStore(
            DeckDocument(id = "talk", slides = listOf(SlideSpec(id = "s1"))),
            initialLoad = DeckLoadState.Loaded,
        )
        val element = DocumentElementInspectorController(store)
        element.selectLocation("s1", 0)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = element,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store, deckDir = deckDir, assetsDir = assetsDir),
        )
        workspace.ioScope = CoroutineScope(job + dispatcher)
        workspace.imageFileChooser = { chosen }
        return Studio(workspace, element)
    }

    /** Runs the import's coroutine until [done], or for [millis]. */
    private fun pump(millis: Long, done: () -> Boolean = { false }) {
        val deadline = System.nanoTime() + millis * 1_000_000L
        while (!done() && System.nanoTime() < deadline) {
            Snapshot.sendApplyNotifications()
            dispatcher.scheduler.runCurrent()
            Thread.sleep(5)
        }
    }

    @Test
    fun imageThatArrivesDuringADragIsInsertedWhenTheDragEnds() {
        val studio = studio(png(outside.resolve("hero.png"), 8))
        studio.workspace.insertElement(InsertElementKind.Image)
        assertTrue(studio.element.beginGesture("Resize"))

        pump(5_000) { Files.isRegularFile(deckDir.resolve("talk.assets/hero.png")) }
        pump(500)
        assertEquals(emptyList(), studio.images)
        assertTrue(studio.element.hasActiveTransaction, "the import must not end the drag")

        studio.element.commitGesture()
        pump(5_000) { studio.images.isNotEmpty() }
        assertEquals(listOf("hero.png"), studio.images)
        assertNull(studio.workspace.imageImportError)
    }

    @Test
    fun imageThatCannotBeInsertedIsReported() {
        val studio = studio(png(outside.resolve("hero.png"), 8))
        studio.workspace.insertElement(InsertElementKind.Image)
        // The deck file changes to one that does not load while the image is copied.
        studio.store.markLoadInvalid(emptyList())

        pump(5_000) { studio.workspace.imageImportError != null }
        assertTrue("hero.png" in assertNotNull(studio.workspace.imageImportError))
        assertEquals(emptyList(), studio.images)
    }

    @Test
    fun imageIsInsertedWhenTheDeckIdChangesWhileItIsCopied() {
        val assetsDir = deckDir.resolve("talk.assets")
        val studio = studio(png(outside.resolve("hero.png"), 8), assetsDir)
        studio.workspace.insertElement(InsertElementKind.Image)
        studio.store.applyExternalChange(studio.store.document.copy(id = "talk-2"))
        assertEquals("talk-2", studio.store.document.id)

        pump(5_000) { studio.images.isNotEmpty() }
        assertEquals(listOf("hero.png"), studio.images)
        assertTrue(Files.isRegularFile(assetsDir.resolve("hero.png")))
        assertNull(studio.workspace.imageImportError)
    }

    @Test
    fun imageThatCannotBeReadIsReportedWhenTheDeckIdChangesMeanwhile() {
        val studio = studio(Files.writeString(outside.resolve("hero.png"), "no image"), deckDir.resolve("talk.assets"))
        studio.workspace.insertElement(InsertElementKind.Image)
        studio.store.applyExternalChange(studio.store.document.copy(id = "talk-2"))

        pump(5_000) { studio.workspace.imageImportError != null }
        assertTrue("hero.png" in assertNotNull(studio.workspace.imageImportError))
        assertEquals(emptyList(), studio.images)
    }
}
