package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.googleFontsLocation
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentReader
import dev.sebastiano.ciacola.document.CiacolaDocumentSyncOptions
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.render.isPlayableDocumentClip
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

/**
 * The images of a deck stay in the deck, and on the stage, when something changes the deck id in the open deck file.
 *
 * The images are clips, because [isPlayableDocumentClip] reads them from the same place as the stage.
 */
@OptIn(ExperimentalPathApi::class)
class DeckIdChangeAssetsTest {
    private val root: Path = Files.createTempDirectory("ciacola-deck-id-change-").toRealPath()
    private val talks: Path = Files.createDirectories(root.resolve("talks"))
    private val pictures: Path = Files.createDirectories(root.resolve("pictures"))
    private val dataDir: Path = root.resolve("data")
    private val recovery: Path = root.resolve("recovery")
    private val document: Path = talks.resolve("My talk.ciacola")
    private val sessions = mutableListOf<ActiveDeckSession>()
    private val watching = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        close()
        root.deleteRecursively()
    }

    /** Closes every open deck. Work that runs now ends first, so that a test can delete files after this. */
    private fun close() {
        runBlocking { assertNotNull(watching.coroutineContext[Job]).children.toList().forEach { it.cancelAndJoin() } }
        sessions.forEach { it.closeFiles() }
        sessions.clear()
    }

    private fun deck(id: String, image: String? = null) = DeckDocument(
        id = id,
        title = "Talk",
        slides = listOf(SlideSpec(id = "slide-1", title = "One", background = image?.let { Fill.Image(image = ImageFillSpec(it)) })),
    )

    private fun writeDocument(deck: DeckDocument, vararg files: Pair<String, ByteArray>) {
        val entries = files.map { (name, bytes) -> CiacolaDocumentEntry.ofBytes(name, bytes) } +
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, CanonicalJson.print(deck).toByteArray())
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), entries, overwrite = true)
    }

    /** Writes a clip with two frames. A different [size] gives a different file. */
    private fun clip(name: String, size: Int): Path {
        val file = Files.createDirectories(pictures.resolve("$size")).resolve(name)
        val writer = ImageIO.getImageWritersBySuffix("gif").next()
        ImageIO.createImageOutputStream(file.toFile()).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            repeat(2) { writer.writeToSequence(IIOImage(BufferedImage(size, size, BufferedImage.TYPE_INT_RGB), null, null), null) }
            writer.endWriteSequence()
        }
        writer.dispose()
        return file
    }

    private fun watch(session: ActiveDeckSession): ActiveDeckSession {
        sessions += session
        assertNotNull(session.fileSync).startBackgroundSync(watching)
        session.documentSync?.startBackgroundSync(watching)
        return session
    }

    /** Opens the document. Studio sees each change, but only [save] writes the document, so no test depends on time. */
    private fun openDocument(): ActiveDeckSession = watch(
        runBlocking {
            val options = CiacolaDocumentSyncOptions(quietTimeMs = { Long.MAX_VALUE }, pollIntervalMs = 10L)
            openDocumentSession(assertNotNull(externalDeckEntryFor(document)), document, dataDir, recovery, loadToken = 0, options)
        },
    )

    private fun openLoose(file: Path): ActiveDeckSession = watch(
        runBlocking { preOpenDeckSession(assertNotNull(externalDeckEntryFor(file)), recovery, loadToken = 0, dataDir = dataDir) },
    )

    private fun sourceOf(session: ActiveDeckSession) = assertIs<DeckSource.File>(session.source)

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, "Not true in time: $what")
            Thread.sleep(5)
        }
    }

    /** Saves the deck as a deck switch and a quit do. */
    private fun save(session: ActiveDeckSession) = assertEquals(CloseFlushResult.Clean, runBlocking { session.saveForClose() })

    /** Changes the id in the open deck file, as a coding agent does. */
    private fun changeIdOutside(session: ActiveDeckSession, id: String) {
        val changed = Files.writeString(root.resolve("changed.json"), CanonicalJson.print(session.store.document.copy(id = id)))
        Files.move(changed, sourceOf(session).file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        waitUntil("Studio loads the new id") { session.store.document.id == id && session.store.sync == SyncState.Saved }
        session.documentSync?.let { sync -> waitUntil("the change is noticed") { sync.sync == SyncState.Dirty } }
        save(session)
    }

    /** Imports [picture] with what Studio passes to the import, and shows it on a new slide. */
    private fun importOnNewSlide(session: ActiveDeckSession, picture: Path): String {
        val source = sourceOf(session)
        val outcome = importImageAssetWithResult(
            sourceFile = picture,
            deckId = session.store.document.id,
            deckDir = source.file.parent,
            assetsDir = source.assetsDir,
        )
        val src = assertNotNull(outcome.relativeSrc, outcome.errorMessage)
        assertTrue(
            session.store.edit("Insert") { deck ->
                val slide = SlideSpec(id = "slide-${deck.slides.size + 1}", background = Fill.Image(image = ImageFillSpec(src)))
                deck.copy(slides = deck.slides + slide)
            },
        )
        save(session)
        return src
    }

    private fun isOnStage(session: ActiveDeckSession, src: String): Boolean =
        isPlayableDocumentClip(session.store.document.id, src, resolveDeckAssetsRootDir(session.source, fallbackResourceDir = null))

    private fun inDocument(src: String): ByteArray? = CiacolaDocumentReader.open(document).use { reader ->
        if ("assets/$src" in reader.entryNames) reader.readBytes("assets/$src") else null
    }

    @Test
    fun `an image that was imported between two id changes stays in the document`() {
        writeDocument(deck("talk"))
        val session = openDocument()
        changeIdOutside(session, "talk-2")
        val picture = clip("photo.gif", size = 8)
        val src = importOnNewSlide(session, picture)
        changeIdOutside(session, "talk-3")
        assertContentEquals(Files.readAllBytes(picture), inDocument(src))
        assertTrue(isOnStage(session, src))
        close()

        // Another computer has no unpacked files yet.
        dataDir.deleteRecursively()
        val again = openDocument()
        assertEquals("talk-3", again.store.document.id)
        assertTrue(isOnStage(again, src))
        assertContentEquals(Files.readAllBytes(picture), Files.readAllBytes(assertNotNull(sourceOf(again).assetsDir).resolve(src)))
    }

    @Test
    fun `two images with the same name both reach the document when the id changes between them`() {
        writeDocument(deck("talk"))
        val session = openDocument()
        val first = clip("photo.gif", size = 8)
        val second = clip("photo.gif", size = 16)
        val firstSrc = importOnNewSlide(session, first)
        changeIdOutside(session, "talk-2")
        val secondSrc = importOnNewSlide(session, second)
        assertContentEquals(Files.readAllBytes(first), inDocument(firstSrc))
        assertContentEquals(Files.readAllBytes(second), inDocument(secondSrc))
    }

    @Test
    fun `images of a changed document with another id are on the stage`() {
        writeDocument(deck("talk"))
        val session = openDocument()
        writeDocument(deck("talk-2", image = "new.gif"), "assets/new.gif" to Files.readAllBytes(clip("new.gif", size = 8)))
        waitUntil("the changed document loads") { session.store.document.id == "talk-2" }
        assertTrue(isOnStage(session, "new.gif"))
    }

    @Test
    fun `after an id change the first image stays on the stage and a Google font goes to the same folder`() {
        writeDocument(deck("talk"))
        val session = openDocument()
        val src = importOnNewSlide(session, clip("photo.gif", size = 8))
        changeIdOutside(session, "talk-2")
        assertTrue(isOnStage(session, src))
        val source = sourceOf(session)
        assertEquals(source.file.resolveSibling("talk.assets"), source.googleFontsLocation(session.store.document.id).assetsDir)
    }

    @Test
    fun `an image of a loose deck file stays on the stage when the id changes`() {
        val file = Files.writeString(talks.resolve("talk.deck.json"), CanonicalJson.print(deck("talk")))
        val session = openLoose(file)
        val first = importOnNewSlide(session, clip("first.gif", size = 8))
        assertTrue(Files.isRegularFile(talks.resolve("talk.assets").resolve(first)))
        changeIdOutside(session, "talk-2")
        assertTrue(isOnStage(session, first))

        val second = importOnNewSlide(session, clip("second.gif", size = 16))
        changeIdOutside(session, "talk-3")
        close()
        val again = openLoose(file)
        assertEquals("talk-3", again.store.document.id)
        assertTrue(isOnStage(again, first) && isOnStage(again, second))
    }
}
