package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.StageHostCallbacks
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CopiedElementsMarker
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher

/** Files and pictures from other apps, dropped on the slide or pasted there. */
@OptIn(ExperimentalCoroutinesApi::class)
class StudioMediaImportTest {
    private val temp: Path = Files.createTempDirectory("ciacola-media-import")
    private val outside: Path = Files.createDirectories(temp.resolve("outside"))
    private val assets: Path = Files.createDirectories(temp.resolve("deck/talk.assets"))
    private val dispatcher = StandardTestDispatcher()
    private val job = SupervisorJob()
    private val clipboard = FakeClipboard()

    private val title = NodeSpec(
        id = "title",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 80.0),
        text = TextPayload(value = RichTextValue.Plain("Hello")),
    )
    private val document = DeckDocument(
        id = "talk",
        slides = listOf(
            SlideSpec(id = "s1", nodes = listOf(title)),
            SlideSpec(id = "s2"),
            SlideSpec(id = "back", reprise = "s1"),
        ),
    )
    private val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
    private val element = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store),
        elementController = element,
        themeController = DocumentThemeInspectorController(store),
        lintController = DocumentDeckLintController(store, deckDir = temp.resolve("deck"), assetsDir = assets),
    ).also {
        it.ioScope = CoroutineScope(job + dispatcher)
        it.media.clipboard = clipboard
    }

    @BeforeTest
    fun connectTheStage() {
        DocumentElementArrangeOps.clearNodeClipboardForTests()
        DocumentElementArrangeOps.registerHostCallbacks(element, StageHostCallbacks(media = workspace.media))
    }

    @AfterTest
    fun cleanUp() {
        job.cancel()
        DocumentElementArrangeOps.unregisterHostCallbacks(element)
        DocumentElementArrangeOps.clearNodeClipboardForTests()
        temp.toFile().deleteRecursively()
    }

    private fun images(slide: String = "s1"): List<NodeSpec> =
        store.document.slides.first { it.id == slide }.nodes.filter { it.image != null }

    private fun sources(slide: String = "s1"): List<String?> = images(slide).map { it.image?.src }

    private fun assetNames(): List<String> = assets.toFile().list().orEmpty().sorted()

    private fun centerOf(node: NodeSpec): Offset = node.frame!!.let { frame ->
        Offset((frame.x!! + frame.w!! / 2).toFloat(), (frame.y!! + frame.h!! / 2).toFloat())
    }

    private fun drop(vararg files: Path, at: Offset = Offset(600f, 400f)): Boolean =
        workspace.media.dropMedia(StageMedia(files = files.toList()), at)

    private fun paste(at: Offset? = null): Boolean = DocumentElementArrangeOps.pasteNodes(element, at)

    /** Runs the import's coroutine until [done], or for [millis]. */
    private fun pump(millis: Long = 5_000, done: () -> Boolean = { false }) {
        val deadline = System.nanoTime() + millis * 1_000_000L
        while (!done() && System.nanoTime() < deadline) {
            Snapshot.sendApplyNotifications()
            dispatcher.scheduler.runCurrent()
            Thread.sleep(5)
        }
    }

    @Test
    fun aDroppedFileIsCenteredAtTheDropPointAndSelected() {
        assertTrue(drop(writePng(outside.resolve("hero.png")), at = Offset(600f, 400f)))
        pump { images().isNotEmpty() }

        val image = images().single()
        assertEquals("hero.png", image.image?.src)
        assertEquals(Offset(600f, 400f), centerOf(image))
        assertEquals(setOf(image.id), element.selectedNodeIds)
        assertEquals(listOf("hero.png"), assetNames())
        assertNull(workspace.imageImportError)
    }

    @Test
    fun anImageGetsTheProportionsOfItsPicture() {
        fun sizeOf(file: Path): Pair<Double?, Double?> {
            val before = images().size
            assertTrue(drop(file, at = Offset(900f, 500f)))
            pump { images().size > before }
            val image = images().last()
            assertEquals(Offset(900f, 500f), centerOf(image))
            return image.frame?.w to image.frame?.h
        }
        fun png(name: String, width: Int, height: Int): Path = outside.resolve(name).also { file ->
            ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", file.toFile())
        }
        val svg = Files.writeString(
            outside.resolve("tall.svg"),
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 40"><rect width="10" height="40"/></svg>""",
        )

        assertEquals(480.0 to 270.0, sizeOf(png("wide.png", 160, 90)))
        assertEquals(240.0 to 480.0, sizeOf(png("tall.png", 50, 100)))
        assertEquals(480.0 to 480.0, sizeOf(png("square.png", 7, 7)))
        assertEquals(480.0 to 24.0, sizeOf(png("line.png", 500, 1)), "a line can still be grabbed")
        assertEquals(120.0 to 480.0, sizeOf(svg))
    }

    @Test
    fun aPictureIsSavedAsAPngWithItsTransparencyAndReplacesNoFile() {
        val earlier = writePng(assets.resolve("dropped-image.png"), size = 32)
        val earlierBytes = Files.readAllBytes(earlier)
        val halfRed = 0x80FF0000.toInt()

        assertTrue(workspace.media.dropMedia(StageMedia(picture = picture(halfRed)), Offset(600f, 400f)))
        pump { images().isNotEmpty() }

        assertEquals(listOf<String?>("dropped-image-2.png"), sources())
        assertContentEquals(earlierBytes, Files.readAllBytes(earlier))
        assertEquals(halfRed, ImageIO.read(assets.resolve("dropped-image-2.png").toFile()).getRGB(1, 1))
    }

    @Test
    fun filesWinOverAPicture() {
        val file = writePng(outside.resolve("hero.png"))
        val both = FakeTransferable(
            mapOf(DataFlavor.imageFlavor to picture(-1), DataFlavor.javaFileListFlavor to listOf(file.toFile())),
        )
        assertEquals(StageMedia(files = listOf(file)), readStageMedia(both))

        val noFiles = FakeTransferable(mapOf(DataFlavor.imageFlavor to picture(-1), DataFlavor.javaFileListFlavor to emptyList<Any>()))
        assertNotNull(readStageMedia(noFiles)?.picture, "an empty list of files does not hide the picture")
    }

    @Test
    fun filesAreReadFromTheirAddressesWhenJavaCannotReadTheList() {
        val first = writePng(outside.resolve("a photo.png"))
        val second = writePng(outside.resolve("hero.png"))
        // As PCManFM does it: a zero byte ends the list. Java throws for it.
        val addresses = "${first.toUri()}\r\nhttps://example.com/a.png\r\n${second.toUri()}\u0000"
        val asText = DataFlavor("text/uri-list;class=java.lang.String")
        val copied = object : Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor, asText)

            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in transferDataFlavors

            override fun getTransferData(flavor: DataFlavor): Any =
                if (flavor == asText) addresses else throw IOException("not an address")
        }

        assertEquals(StageMedia(files = listOf(first, second)), readStageMedia(copied))
    }

    @Test
    fun aDragWithoutFilesOrAPictureIsNotForTheSlide() {
        assertFalse(hasStageMedia(StringSelection("text").transferDataFlavors.toList()))
        assertTrue(hasStageMedia(listOf(DataFlavor.stringFlavor, DataFlavor.javaFileListFlavor)))
        assertTrue(hasStageMedia(listOf(DataFlavor.imageFlavor)))
    }

    @Test
    fun aDragThatCanOnlyMoveOrLinkIsNotForTheSlide() {
        assertTrue(offersCopy(DnDConstants.ACTION_COPY))
        assertTrue(offersCopy(DnDConstants.ACTION_COPY_OR_MOVE))
        assertFalse(offersCopy(DnDConstants.ACTION_MOVE))
        assertFalse(offersCopy(DnDConstants.ACTION_LINK))
        assertFalse(offersCopy(DnDConstants.ACTION_NONE))
    }

    @Test
    fun pasteTakesWhatWasCopiedLast() {
        element.selectNode("title")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(element))

        clipboard.held = pictureOf(picture(-1))
        assertTrue(paste(at = Offset(700f, 500f)))
        pump { images().isNotEmpty() }
        assertEquals(listOf<String?>("pasted-image.png"), sources(), "media copied after the elements")
        assertEquals(Offset(700f, 500f), centerOf(images().single()))

        element.selectNode("title")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(element))
        assertTrue(paste())
        assertEquals(1, images().size, "elements copied after the media")
        assertEquals(2, store.document.slides.first().nodes.count { it.text != null })

        clipboard.held = StringSelection("text")
        assertTrue(paste())
        assertEquals(3, store.document.slides.first().nodes.count { it.text != null }, "a copied text hides no elements")
    }

    @Test
    fun cutElementsWinOverOlderMediaToo() {
        clipboard.held = pictureOf(picture(-1))
        element.selectNode("title")
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(element))

        assertTrue(paste())
        assertEquals(listOf("title"), store.document.slides.first().nodes.map { it.id })
    }

    @Test
    fun eachCopyMarksTheClipboardWithAnIdOfItsOwn() {
        fun copiedId(): Any? {
            element.selectNode("title")
            assertTrue(DocumentElementArrangeOps.copySelectedNodes(element))
            return clipboard.held?.getTransferData(CopiedElementsMarker.flavor)
        }
        assertNotEquals(assertNotNull(copiedId()), assertNotNull(copiedId()))
    }

    @Test
    fun elementsWinWhenABusyClipboardDidNotTakeTheMarker() {
        clipboard.held = pictureOf(picture(-1))
        clipboard.isBusy = true
        element.selectNode("title")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(element))

        assertTrue(paste())
        assertEquals(2, store.document.slides.first().nodes.count { it.text != null }, "the media is older than the elements")

        workspace.media.refresh(returned = true)
        assertTrue(workspace.media.isMediaCopiedLast(), "the user can have copied in another app")
    }

    @Test
    fun severalFilesAreAddedApartInOneUndoStep() {
        val files = List(60) { writePng(outside.resolve("f$it.png"), size = it + 1) }.toTypedArray()

        assertTrue(drop(*files, at = Offset(1_900f, 1_070f)))
        pump(20_000) { images().isNotEmpty() }

        assertEquals(60, images().size)
        val centers = images().map(::centerOf)
        assertEquals(60, centers.toSet().size, "no image hides another")
        assertTrue(centers.all { it.x in 0f..1_920f && it.y in 0f..1_080f }, "every image shows on the slide")
        assertEquals(images().map { it.id }.toSet(), element.selectedNodeIds)
        assertEquals(listOf("Insert 60 images"), store.undoHistoryLabels())

        store.undo()
        assertEquals(document, store.document)
    }

    @Test
    fun pastedFilesDoNotHideEachOther() {
        clipboard.held = filesOf(writePng(outside.resolve("a.png"), 8), writePng(outside.resolve("b.png"), 9))
        assertTrue(paste())
        pump { images().isNotEmpty() }

        val (first, second) = images().map(::centerOf)
        assertEquals(Offset(960f, 540f), first)
        assertEquals(Offset(984f, 564f), second)
    }

    @Test
    fun filesThatCannotBeUsedAreNamedInOneMessageAndTheOthersAreAdded() {
        val video = Files.writeString(outside.resolve("clip.mp4"), "video")
        val folder = Files.createDirectories(outside.resolve("Photos.png"))
        val broken = Files.writeString(outside.resolve("broken.png"), "no image")

        assertTrue(drop(video, writePng(outside.resolve("hero.png")), folder, broken))
        pump { images().isNotEmpty() }

        assertEquals(listOf<String?>("hero.png"), sources())
        val message = assertNotNull(workspace.imageImportError)
        assertTrue(
            message.startsWith(
                "Could not add 'clip.mp4' and 'Photos.png'. " +
                    "Slides can show only bmp, gif, jpeg, jpg, png, svg and webp files.",
            ),
            message,
        )
        assertTrue("broken.png" in message, message)
    }

    @Test
    fun aVideoAloneChangesNothingAndSaysWhatWorks() {
        assertTrue(drop(Files.writeString(outside.resolve("clip.mov"), "video")))
        pump { workspace.imageImportError != null }

        assertEquals(
            "Could not add 'clip.mov'. Slides can show only bmp, gif, jpeg, jpg, png, svg and webp files.",
            workspace.imageImportError,
        )
        assertEquals(document, store.document)
        assertEquals(emptyList(), assetNames())
    }

    @Test
    fun aLongListOfUnsupportedFilesIsShortened() {
        assertNull(unsupportedFilesMessage(emptyList()))
        val message = assertNotNull(unsupportedFilesMessage(listOf("a.mp3", "b.mp3", "c.mp3", "d.mp3", "e.mp3")))
        assertTrue(message.startsWith("Could not add 'a.mp3', 'b.mp3', 'c.mp3' and 2 more files. "), message)
    }

    @Test
    fun theMediaGoesToTheSlideWhereItWasDropped() {
        assertTrue(drop(writePng(outside.resolve("hero.png"))))
        element.selectLocation("s2", 0)
        pump { images().isNotEmpty() }

        assertEquals(listOf<String?>("hero.png"), sources("s1"))
        assertEquals(emptyList(), images("s2"))
        assertEquals(emptySet(), element.selectedNodeIds)
    }

    @Test
    fun nothingIsAddedToADeckThatWasOpenedMeanwhile() {
        assertTrue(drop(writePng(outside.resolve("hero.png"))))
        val next = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        workspace.swapControllers(
            next,
            DocumentTimelineController(next),
            DocumentElementInspectorController(next),
            DocumentThemeInspectorController(next),
            DocumentDeckLintController(next),
            null,
            null,
        )
        pump { Files.exists(assets.resolve("hero.png")) }
        pump(300)

        assertEquals(document, next.document)
        assertEquals(document, store.document)
        assertNull(workspace.imageImportError)
    }

    @Test
    fun mediaDroppedDuringADragWaitsForItsEnd() {
        assertTrue(element.beginGesture("Resize"))
        assertTrue(drop(writePng(outside.resolve("hero.png"))))
        pump { Files.exists(assets.resolve("hero.png")) }
        pump(300)
        assertEquals(emptyList(), images())
        assertTrue(element.hasActiveTransaction, "the drop must not end the drag")

        element.commitGesture()
        pump { images().isNotEmpty() }
        assertEquals(listOf<String?>("hero.png"), sources())
    }

    @Test
    fun aDropSavesTheTextThatIsBeingTypedFirst() {
        assertTrue(element.startInlineTextEdit("title"))
        assertTrue(element.previewInlineTextEdits(listOf(TextRangeEdit(5, 0, "!")), "Hello!"))

        assertTrue(drop(writePng(outside.resolve("hero.png"))))
        assertNull(element.inlineEditingNodeId)
        assertEquals(1, store.undoHistoryLabels().size, "the text is saved before the image arrives")
        pump { images().isNotEmpty() }

        store.undo()
        assertEquals(emptyList(), images())
        assertEquals("Hello!", store.document.slides.first().nodes.single().text?.value?.plainText)
    }

    private fun assertRefused() {
        clipboard.held = pictureOf(picture(-1))
        assertFalse(drop(writePng(outside.resolve("hero.png"))))
        assertFalse(paste())
        pump(200)
        assertEquals(document, store.document)
        assertEquals(emptyList(), assetNames())
        assertFalse(workspace.media.showsDropHighlight)
    }

    @Test
    fun aReadOnlyDeckTakesNoMedia() {
        assertTrue(workspace.media.showsDropHighlight)
        store.setSyncState(SyncState.ReadOnly("test"))
        assertRefused()
    }

    @Test
    fun reviewModeTakesNoMedia() {
        workspace.switchMode(StudioMode.Review)
        assertRefused()
    }

    @Test
    fun theOverviewTakesNoMedia() {
        workspace.overview.isVisible = true
        assertRefused()
    }

    @Test
    fun aReturnSlideTakesNoMedia() {
        element.selectLocation("back", 0)
        assertRefused()
    }
}
