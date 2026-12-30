package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule

/** Copy, Cut and Paste Slide in one deck and between decks. */
@OptIn(ExperimentalCoroutinesApi::class)
class StudioSlideClipboardTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root = Files.createTempDirectory("ciacola-slide-clipboard-")
    private val dispatcher = StandardTestDispatcher()
    private val job = SupervisorJob()

    @BeforeTest
    fun emptyClipboard() {
        StudioSlideClipboard.content = null
    }

    @AfterTest
    fun cleanUp() {
        job.cancel()
        StudioSlideClipboard.content = null
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    private val frame = FrameSpec(0.0, 0.0, 100.0, 40.0)

    private fun image(src: String) = NodeSpec(id = "i", frame = frame, image = ImagePayload(src = src))

    /** The controllers of the open deck [id]. Its files are in the folder [id] of [root]. */
    private inner class Deck(val id: String, vararg slides: SlideSpec, readOnly: Boolean = false) {
        val folder: Path = root.resolve(id).createDirectories()
        val store = DeckDocumentStore(
            DeckDocument(
                id = id,
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                defaultTheme = "dark",
                slides = slides.toList(),
            ),
            initialLoad = DeckLoadState.Loaded,
        ).also { if (readOnly) it.loadInitial(it.document, readOnlyReason = "An example") }
        val timeline = DocumentTimelineController(store)
        val element = DocumentElementInspectorController(store).also { it.selectLocation(slides.first().id, 0) }
        val theme = DocumentThemeInspectorController(store)
        val lint = DocumentDeckLintController(store, deckDir = folder)

        fun file(src: String, content: String) {
            val file = folder.resolve("$id.assets").resolve(src)
            file.parent.createDirectories()
            file.writeText(content)
        }

        /** The files in the assets folder, by name. */
        fun files(): Map<String, String> =
            folder.resolve("$id.assets").toFile().listFiles().orEmpty().associate { it.name to it.toPath().readText() }
    }

    private fun open(deck: Deck) = StudioWorkspaceController(
        store = deck.store,
        timelineController = deck.timeline,
        elementController = deck.element,
        themeController = deck.theme,
        lintController = deck.lint,
    )

    private fun StudioWorkspaceController.switchTo(deck: Deck) =
        updateBindings(deck.store, deck.timeline, deck.element, deck.theme, deck.lint, newSyncController = null)

    private fun StudioWorkspaceController.ids() = store.document.slides.map { it.id }

    private fun StudioWorkspaceController.menu(slideId: String) =
        slideMenuEntries(slideId).filterIsInstance<CiacolaContextMenuEntry.Action>().associateBy { it.label }

    /** Runs the coroutines of the workspace until [done], for at most five seconds. */
    private fun pump(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            Snapshot.sendApplyNotifications()
            dispatcher.scheduler.runCurrent()
            Thread.sleep(5)
        }
        assertTrue(done(), "it did not happen in time")
    }

    @Test
    fun aCopiedSlideIsPastedAfterTheClickedSlideInOneUndoStep() {
        val workspace = open(Deck("d", SlideSpec(id = "a", title = "Before"), SlideSpec(id = "b")))
        val before = workspace.store.document
        assertTrue(workspace.copySlide("a"))
        assertFalse(workspace.store.canUndo, "a copy changes nothing")

        workspace.pasteSlide("b")
        assertEquals(listOf("a", "b", "a-copy"), workspace.ids())
        assertEquals("a-copy", workspace.presentedSlideId, "the new slide shows")
        assertNull(workspace.notice)

        workspace.store.undo()
        assertEquals(before, workspace.store.document)
        assertFalse(workspace.store.canUndo, "one undo step")
    }

    @Test
    fun theClipboardKeepsTheSlideAsItWasCopied() {
        val workspace = open(Deck("d", SlideSpec(id = "a", title = "Before"), SlideSpec(id = "b")))
        workspace.copySlide("a")
        workspace.store.edit("Rename") { doc -> doc.copy(slides = doc.slides.map { it.copy(title = "After") }) }
        workspace.pasteSlide("a")
        assertEquals(listOf<String?>("After", "Before", "After"), workspace.store.document.slides.map { it.title })
    }

    @Test
    fun aCopyHasTheTextThatWasTypedButNotSavedYet() {
        val workspace = open(Deck("d", SlideSpec(id = "a", title = "Before")))
        val rename = { doc: DeckDocument -> doc.copy(slides = doc.slides.map { it.copy(title = "Typed") }) }
        workspace.pendingTextEdits.register(flush = { workspace.store.edit("Rename", transform = rename) })
        workspace.copySlide("a")
        assertEquals("Typed", StudioSlideClipboard.content?.copied?.single()?.slide?.title)
    }

    @Test
    fun aSlideThatIsCutAndPastedBackKeepsItsIdAndComments() {
        val workspace = open(Deck("d", SlideSpec(id = "a"), SlideSpec(id = "b"), SlideSpec(id = "c")))
        val reviews = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = root.resolve("review"),
                workspaceRoot = root,
                envProvider = { null },
                systemPropertyProvider = { null },
                useWatchService = false,
                configFile = root.resolve("review-config.json"),
            ),
        )
        workspace.reviewStore = reviews
        runBlocking {
            reviews.submitComment(
                SlideReviewComment(
                    id = "on-a",
                    sceneIndex = 0,
                    frameIndex = 0,
                    sceneCount = 1,
                    frameCount = 1,
                    stageX = 0f,
                    stageY = 0f,
                    target = ReviewTargetHit(kind = "Slide", label = "Slide"),
                    note = "note",
                    createdAt = "2026-12-24T00:00:00Z",
                    slideId = "a",
                ),
                dispatchImmediate = false,
            )
        }

        assertTrue(workspace.cutSlide("a"))
        assertEquals(listOf("b", "c"), workspace.ids())
        workspace.pasteSlide("c")
        assertEquals(listOf("b", "c", "a"), workspace.ids())
        workspace.pasteSlide("b")
        assertEquals(listOf("b", "a-copy", "c", "a"), workspace.ids(), "only one slide can have the id")
    }

    @Test
    fun theLastPlayingSlideIsNotCutAndTheClipboardStays() {
        val workspace = open(Deck("d", SlideSpec(id = "a"), SlideSpec(id = "b", skipped = true)))
        workspace.copySlide("b")
        assertFalse(workspace.cutSlide("a"))
        assertEquals(LAST_PLAYING_SLIDE_MESSAGE, workspace.notice?.message)
        assertEquals("b", StudioSlideClipboard.content?.copied?.single()?.slide?.id)
    }

    @Test
    fun aSlideFromAReadOnlyDeckBringsItsImageToAnotherDeck() {
        val source = Deck("theirs", SlideSpec(id = "a", nodes = listOf(image("logo.png"))), readOnly = true)
        source.file("logo.png", "theirs")
        val target = Deck("mine", SlideSpec(id = "a"), SlideSpec(id = "b"))
        target.file("logo.png", "mine")
        val workspace = open(source)

        assertEquals(setOf("Copy Slide"), workspace.menu("a").keys)
        workspace.menu("a").getValue("Copy Slide").onClick()
        workspace.pasteSlide("a")
        assertEquals(listOf("a"), workspace.ids(), "a read-only deck takes no slide")

        workspace.switchTo(target)
        val before = target.store.document
        workspace.pasteSlide("a")
        assertEquals(listOf("a", "a-copy", "b"), workspace.ids())
        assertEquals("logo-2.png", target.store.document.slides[1].nodes.single().image?.src)
        assertEquals(mapOf("logo.png" to "mine", "logo-2.png" to "theirs"), target.files())
        assertNull(workspace.notice)

        target.store.undo()
        assertEquals(before, target.store.document)
        assertFalse(target.store.canUndo, "one undo step")
    }

    @Test
    fun theNoticeCountsMissingFilesAndZoomsWithoutASlide() {
        val zoom = NodeSpec(id = "z", frame = frame, zoom = ZoomPayload(target = "b"))
        val source = Deck("theirs", SlideSpec(id = "a", nodes = listOf(image("gone.png"), zoom)), SlideSpec(id = "b"))
        val workspace = open(source)
        workspace.copySlide("a")
        workspace.switchTo(Deck("mine", SlideSpec(id = "x")))
        workspace.pasteSlide("x")

        assertEquals(listOf("x", "a"), workspace.ids())
        val notice = assertNotNull(workspace.notice)
        assertEquals(StudioNotice.Kind.Warning, notice.kind)
        assertEquals(
            "Pasted the slide. 1 file could not be found or copied. 1 zoom shows a slide that is not in this deck.",
            notice.message,
        )
    }

    @Test
    fun severalSlidesGoToAnotherDeckTogetherWithOneMessage() {
        fun zoom(target: String) = NodeSpec(id = "z", frame = frame, zoom = ZoomPayload(target = target))
        val source = Deck(
            "theirs",
            SlideSpec(id = "a", nodes = listOf(image("gone.png"), zoom("c"))),
            SlideSpec(id = "b"),
            SlideSpec(id = "c", nodes = listOf(image("gone.png"), zoom("b"))),
        )
        val target = Deck("mine", SlideSpec(id = "a"), SlideSpec(id = "x"))
        val workspace = open(source)
        assertTrue(workspace.copySlides(listOf("c", "a")))
        workspace.switchTo(target)
        val before = target.store.document
        workspace.pasteSlide("a")

        assertEquals(listOf("a", "a-copy", "c", "x"), workspace.ids())
        assertEquals("c", target.store.document.slides[1].nodes.last().zoom?.target)
        assertEquals(
            "Pasted 2 slides. 1 file could not be found or copied. 1 zoom shows a slide that is not in this deck.",
            workspace.notice?.message,
        )
        assertEquals("Paste 2 slides", target.store.undoLabel)
        target.store.undo()
        assertEquals(before, target.store.document)
        assertFalse(target.store.canUndo, "one undo step")
    }

    @Test
    fun aDeckSwitchWhileFilesAreCopiedPastesNothingAndLeavesNoFiles() {
        val source = Deck("theirs", SlideSpec(id = "a", nodes = listOf(image("logo.png"))))
        source.file("logo.png", "theirs")
        val target = Deck("mine", SlideSpec(id = "x"))
        val other = Deck("other", SlideSpec(id = "y"))
        val workspace = open(source)
        workspace.ioScope = CoroutineScope(job + dispatcher)
        workspace.copySlide("a")
        workspace.switchTo(target)
        workspace.pasteSlide("x")
        // The paste copies its files first, and then waits for the end of a drag that started in the meantime.
        assertTrue(target.element.beginGesture("Move"))
        pump { target.files().isNotEmpty() }
        assertEquals(listOf("x"), workspace.ids())

        workspace.switchTo(other)
        pump { target.files().isEmpty() }
        assertEquals(listOf("y"), workspace.ids())
        assertEquals(listOf("x"), target.store.document.slides.map { it.id })
    }

    @Test
    fun aPasteThatCopiesFilesInTheBackgroundLandsInTheDeck() {
        val source = Deck("theirs", SlideSpec(id = "a", nodes = listOf(image("logo.png"))))
        source.file("logo.png", "theirs")
        val target = Deck("mine", SlideSpec(id = "x"))
        val workspace = open(source)
        workspace.ioScope = CoroutineScope(job + dispatcher)
        workspace.copySlide("a")
        workspace.switchTo(target)
        workspace.pasteSlide("x")
        workspace.pasteSlide("x")
        pump { target.store.document.slides.size == 3 }
        assertEquals(listOf("x", "a-copy", "a"), workspace.ids())
        assertEquals(mapOf("logo.png" to "theirs"), target.files())
    }

    @Test
    fun theSlideMenuOffersTheCommands() {
        val workspace = open(Deck("d", SlideSpec(id = "a"), SlideSpec(id = "b")))
        val labels = workspace.menu("a").keys.toList()
        assertEquals(listOf("Cut Slide", "Copy Slide", "Paste Slide"), labels.subList(3, 6))
        assertFalse(workspace.menu("a").getValue("Paste Slide").enabled, "nothing is copied yet")

        workspace.menu("a").getValue("Copy Slide").onClick()
        val paste = workspace.menu("b").getValue("Paste Slide")
        assertTrue(paste.enabled)
        paste.onClick()
        assertEquals(listOf("a", "b", "a-copy"), workspace.ids())
        workspace.menu("a").getValue("Cut Slide").onClick()
        assertEquals(listOf("b", "a-copy"), workspace.ids())
    }
}
